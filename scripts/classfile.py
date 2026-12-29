"""Check class boundaries and identities without loading release artifacts."""
from io import BytesIO


# JVMS 4.4. Utf8 and Class entries are decoded separately below.
_WIDTHS = {3: 4, 4: 4, 5: 8, 6: 8, 8: 2, 9: 4, 10: 4, 11: 4, 12: 4,
           15: 3, 16: 2, 17: 4, 18: 4, 19: 2, 20: 2}


def check_class(name, data):
    stream = BytesIO(data)

    def read(size):
        value = stream.read(size)
        if len(value) != size:
            raise ValueError(f"Truncated class: {name}")
        return value

    def number(size=2):
        return int.from_bytes(read(size), "big")

    if read(8) != b"\xca\xfe\xba\xbe\x00\x00\x00\x45":
        raise ValueError(f"Expected Java 25 bytecode: {name}")
    count = number()
    utf8, classes = {}, {}
    index = 1
    while index < count:
        tag = number(1)
        if tag == 1:
            utf8[index] = read(number())
        elif tag == 7:
            classes[index] = number()
        elif tag in _WIDTHS:
            read(_WIDTHS[tag])
        else:
            raise ValueError(f"Invalid constant pool tag in {name}")
        index += 2 if tag in (5, 6) else 1
    read(2)  # access flags
    this_class = utf8.get(classes.get(number()))
    if index != count or this_class != name[:-6].encode("utf-8"):
        raise ValueError(f"Class identity mismatch: {name}")
    if any(not utf8.get(ref) for ref in classes.values()):
        raise ValueError(f"Invalid class name reference: {name}")
    def valid_parent(ref):
        return ref in classes and utf8[classes[ref]] != this_class

    if not valid_parent(number()) or any(not valid_parent(number()) for _ in range(number())):
        raise ValueError(f"Invalid parent class or interface: {name}")

    def attributes(section):
        code_seen = False
        for _ in range(number()):
            kind = utf8.get(number())
            if not kind:
                raise ValueError(f"Invalid attribute name in {name}")
            size = number(4)
            if kind != b"Code":
                read(size)
                continue
            if section != "methods" or code_seen:
                raise ValueError(f"Invalid Code attribute in {name}")
            code_seen = True
            end = stream.tell() + size
            read(4)  # max_stack and max_locals
            length = number(4)
            if not 0 < length < 65536 or stream.tell() + length + 4 > end:
                raise ValueError(f"Invalid Code length in {name}")
            read(length)
            for _ in range(number()):
                start, stop, handler, catch = number(), number(), number(), number()
                if not (start < stop <= length and handler < length) or (catch and catch not in classes):
                    raise ValueError(f"Invalid Code exception table in {name}")
            attributes("code")
            if stream.tell() != end:
                raise ValueError(f"Invalid Code attribute boundary in {name}")
        return code_seen

    for section in ("fields", "methods"):
        members = number()
        if section == "methods" and not members:
            raise ValueError(f"Missing production methods in {name}")
        for _ in range(members):
            flags = number()
            if number() not in utf8 or number() not in utf8:
                raise ValueError(f"Invalid {section} in {name}")
            has_code = attributes(section)
            if section == "methods" and has_code == bool(flags & 0x0500):  # native or abstract
                raise ValueError(f"Invalid method Code in {name}")
    attributes("class")
    if stream.read(1):
        raise ValueError(f"Unexpected trailing bytes in {name}")
