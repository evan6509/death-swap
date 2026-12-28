package com.deathswap;

import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginDescriptionFile;
import org.junit.jupiter.api.Test;

import java.lang.classfile.ClassFile;
import java.lang.classfile.constantpool.MemberRefEntry;
import java.lang.invoke.MethodType;
import java.nio.file.Path;
import java.util.jar.JarFile;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class PackagingTest {
    @Test void descriptorAndPlatformSelection() throws Exception {
        boolean spigot = System.getProperty("platform").startsWith("Spigot");
        var platform = Platform.create(mock(Plugin.class));
        assertEquals(spigot ? "Platform" : "RegionPlatform", platform.getClass().getSimpleName());
        var loader = getClass().getClassLoader();
        if (spigot) assertThrows(ClassNotFoundException.class,
                () -> loader.loadClass("io.papermc.paper.threadedregions.scheduler.EntityScheduler"));
        var path = Path.of(Platform.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        try (var jar = new JarFile(path.toFile())) {
            var descriptor = new PluginDescriptionFile(jar.getInputStream(jar.getJarEntry("plugin.yml")));
            assertEquals(DeathSwapPlugin.class, loader.loadClass(descriptor.getMain()));
            assertEquals("26.2", descriptor.getAPIVersion());
            assertTrue(descriptor.getCommands().containsKey("deathswap"));
            assertNotNull(jar.getJarEntry("com/deathswap/RegionPlatform.class"));
            for (var entry : jar.stream().filter(e -> e.getName().endsWith(".class")).toList()) {
                assertTrue(entry.getName().startsWith("com/deathswap/"));
                var model = ClassFile.of().parse(jar.getInputStream(entry).readAllBytes());
                assertEquals(69, model.majorVersion());
                if (spigot && entry.getName().endsWith("/RegionPlatform.class")) continue;
                loader.loadClass(model.thisClass().asInternalName().replace('/', '.')).getDeclaredMethods();
                for (var constant : model.constantPool()) {
                    if (!(constant instanceof MemberRefEntry ref)) continue;
                    var owner = ref.owner().asInternalName().replace('/', '.');
                    if (!owner.startsWith("org.bukkit.") && !owner.startsWith("io.papermc.")) continue;
                    var type = loader.loadClass(owner);
                    String name = ref.name().stringValue(), desc = ref.type().stringValue();
                    if (!desc.startsWith("(")) assertEquals(desc, type.getField(name).getType().descriptorString());
                    else {
                        var method = MethodType.fromMethodDescriptorString(desc, loader);
                        if (name.equals("<init>")) type.getConstructor(method.parameterArray());
                        else assertEquals(method.returnType(), type.getMethod(name, method.parameterArray()).getReturnType());
                    }
                }
            }
        }
    }
}
