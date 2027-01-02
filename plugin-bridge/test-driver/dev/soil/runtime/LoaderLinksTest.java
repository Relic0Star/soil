package dev.soil.runtime;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.jar.*;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;

/** Synthetic plugin JARs with distinct defining loaders. No plugin is started. */
final class LoaderLinksTest {
    private LoaderLinksTest() {}

    private static Path jar(Path dir,String name,String extra,String library,String... types) throws Exception {
        var manifest=new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION,"1.0");
        if (library!=null) manifest.getMainAttributes().put(Attributes.Name.CLASS_PATH,library);
        var path=dir.resolve(name+".jar");
        try (var out=new JarOutputStream(Files.newOutputStream(path,StandardOpenOption.CREATE_NEW),manifest)) {
            if (extra!=null) {
                String descriptor="name: "+name+"\nversion: '1'\napi-version: '1.20'\nmain: fixture.Entry\n"+extra;
                out.putNextEntry(new JarEntry(extra.startsWith("dependencies:") ? "paper-plugin.yml" : "plugin.yml"));
                out.write(descriptor.getBytes(StandardCharsets.UTF_8));
                out.closeEntry();
            }
            for (var type:types) {
                var writer=new ClassWriter(0);
                writer.visit(Opcodes.V17,Opcodes.ACC_PUBLIC|Opcodes.ACC_ABSTRACT|Opcodes.ACC_INTERFACE,
                        "fixture/"+type,null,"java/lang/Object",null);
                if (type.equals("Facade")) writer.visitMethod(Opcodes.ACC_PUBLIC|Opcodes.ACC_ABSTRACT,
                        "token","()Lfixture/Token;",null,null).visitEnd();
                writer.visitEnd();
                out.putNextEntry(new JarEntry("fixture/"+type+".class"));
                out.write(writer.toByteArray());
                out.closeEntry();
            }
        }
        return path;
    }

    private static ExtensionLoader loader(GameApi api,Path path) throws Exception {
        var d=Descriptor.read(path);
        return new ExtensionLoader(d,api,path.resolveSibling(d.name()));
    }
    private static boolean hidden(ExtensionLoader loader,String name) {
        try { loader.loadClass(name);return false; }
        catch (ClassNotFoundException expected) { return true; }
    }
    private static boolean absentFromPluginJar(ExtensionLoader loader,String name) {
        try { loader.loadClass(name,false,false,false);return false; }
        catch (ClassNotFoundException expected) { return true; }
    }
    static void run(BridgeTest h,GameApi api) throws Exception {
        var dir=Files.createDirectory(h.root().resolve("loader-links"));
        jar(dir,"Private",null,null,"Internal");
        String paper="dependencies:\n  server:\n";
        try (var provider=loader(api,jar(dir,"Provider","provides: [TokenApi]\nsoftdepend: [Client]\n",
                    "Private.jar","Token","Choice"));
             var middle=loader(api,jar(dir,"Middle","depend: [TokenApi]\nsoftdepend: [Provider]\n",null,"Facade"));
             var direct=loader(api,jar(dir,"ZDirect","",null,"Choice"));
             var client=loader(api,jar(dir,"Client",paper+"    Middle: {}\n    ZDirect: {}\n",null,"Consumer"));
             var blocked=loader(api,jar(dir,"Blocked",paper+"    Provider:\n      join-classpath: false\n",null,"Fence"));
             var outer=loader(api,jar(dir,"Outer",paper+"    Blocked: {}\n",null))) {
            var found=new LinkedHashMap<String,ExtensionLoader>();
            for (var cl:List.of(client,outer,blocked,direct,middle,provider)) {
                found.put(cl.description.key(),cl);
                for (String alias:cl.description.aliases()) found.put(alias,cl);
            }
            // Resolve the client before its providers, including a soft back edge.
            for (var cl:new LinkedHashSet<>(found.values())) cl.link(found);
            var token=provider.loadClass("fixture.Token");
            h.require(client.loadClass("fixture.Token")==token && client.getGroup().getAccess().canAccess(provider),
                    "cold transitive import agrees with class loader group");
            var facade=client.loadClass("fixture.Facade");
            h.require(facade.getClassLoader()==middle && facade.getMethod("token").getReturnType()==token,
                    "middle plugin exposes the provider's type");
            h.require(absentFromPluginJar(middle,"fixture.Token"),"resolved interface is not a local class");
            h.require(client.loadClass("fixture.Choice").getClassLoader()==direct,"direct import precedes transitive collision");
            h.require(provider.loadClass("fixture.Consumer")==client.loadClass("fixture.Consumer"),
                    "optional back edge can resolve a distinct class");
            h.require(hidden(client,"fixture.Fence") && hidden(client,"fixture.Absent"),"cycle and unrelated class isolation");
            h.require(outer.loadClass("fixture.Fence").getClassLoader()==blocked && hidden(outer,"fixture.Token") &&
                    !outer.getGroup().getAccess().canAccess(provider),"join-classpath false stops the import chain");
            h.require(provider.loadClass("fixture.Internal").getClassLoader()==provider,"owner can load its private library");
            h.require(absentFromPluginJar(provider,"fixture.Internal"),"cached library obeys checkLibraries=false");
            h.require(hidden(client,"fixture.Internal") &&
                    middle.getGroup().getClassByName("fixture.Internal",false,middle)==null,
                    "private library is not re-exported directly or transitively");
            client.getGroup().remove(middle);
            h.require(!client.getGroup().getAccess().canAccess(provider) && client.getGroup().getAccess().canAccess(direct),
                    "removing a link also removes paths through that link");
        }
    }
}
