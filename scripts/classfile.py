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
    if index != count or utf8.get(classes.get(number())) != name[:-6].encode("utf-8"):
        raise ValueError(f"Class identity mismatch: {name}")
    if number() not in classes or any(number() not in classes for _ in range(number())):
        raise ValueError(f"Invalid parent class or interface: {name}")

    def attributes():
        for _ in range(number()):
            if number() not in utf8:
                raise ValueError(f"Invalid attribute name in {name}")
            read(number(4))

    for section in ("fields", "methods"):
        members = number()
        if section == "methods" and not members:
            raise ValueError(f"Missing production methods in {name}")
        for _ in range(members):
            read(2)
            if number() not in utf8 or number() not in utf8:
                raise ValueError(f"Invalid {section} in {name}")
            attributes()
    attributes()
    if stream.read(1):
        raise ValueError(f"Unexpected trailing bytes in {name}")
