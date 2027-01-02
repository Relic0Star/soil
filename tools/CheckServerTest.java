import java.io.*;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.function.UnaryOperator;
import java.util.zip.*;
import javax.tools.ToolProvider;

/** Offline mutation tests for CheckServer. Run from the repository root with JDK 17. */
class CheckServerTest {
    static final String USAGE="java tools/CheckServerTest.java <release-directory> | --jars";
    static final String ZIP="Soil-1.20.1-0.5.9-server.zip", PREFIX="Soil-1.20.1/";
    static final String EXTRA="Extra or duplicate archive entry ";
    static final byte[] MARKER="test-only\n".getBytes(StandardCharsets.UTF_8);
    static final String CORE="regionforge-1.20.1-0.5.9.jar", MOD="soil-plugins-1.20.1-0.1.5.jar",
            RUNTIME="soil-runtime-1.20.1-0.1.5.jar", SETUP="soil-server-setup.jar";
    final Path classes,original,copy;
    int rejected;

    CheckServerTest(Path scratch,Path source) throws IOException {
        classes=Files.createDirectory(scratch.resolve("classes"));
        original=source==null?null:Files.copy(source,scratch.resolve(ZIP));
        copy=source==null?null:Files.createDirectory(scratch.resolve("release")).resolve(ZIP);
        var compiler=ToolProvider.getSystemJavaCompiler();
        if(compiler==null || compiler.run(null,null,null,"--release","17","-proc:none","-encoding","UTF-8",
                "-d",classes.toString(),"tools/CheckServer.java")!=0)
            throw new IOException("Could not compile tools/CheckServer.java with JDK 17");
    }
    void check(String reason) throws Exception {
        String java=Path.of(System.getProperty("java.home"),"bin",File.separatorChar=='\\'?"java.exe":"java").toString();
        var child=new ProcessBuilder(java,"-Dfile.encoding=UTF-8","-cp",classes.toString(),"CheckServer",
                copy.getParent().toString()).redirectErrorStream(true).start();
        String log;
        try(var in=child.getInputStream()){log=new String(in.readAllBytes(),StandardCharsets.UTF_8);}
        int exit=child.waitFor();
        if(reason==null){
            if(exit!=0 || !log.contains("PASS one server ZIP"))throw new IOException("Valid copy failed\n"+log);
        }else{
            if(exit!=1 || !log.contains("java.io.IOException: "+reason))
                throw new IOException("Expected rejection for "+reason+"\n"+log);
            rejected++;
        }
    }
    static void put(ZipOutputStream out,String name,byte[] bytes) throws IOException {
        out.putNextEntry(new ZipEntry(name));
        out.write(bytes);
        out.closeEntry();
    }
    // Rebuild each case independently from our pristine copy. Valid ZIP CRCs
    // ensure that a broken transfer cannot masquerade as a policy rejection.
    static byte[] mutate(byte[] source,String name,UnaryOperator<byte[]> edit) throws IOException {
        return mutate(source,name,edit,MARKER);
    }
    static byte[] mutate(byte[] source,String name,UnaryOperator<byte[]> edit,byte[] addition) throws IOException {
        var buffer=new ByteArrayOutputStream();
        boolean found=false;
        try(var in=new ZipInputStream(new ByteArrayInputStream(source));var out=new ZipOutputStream(buffer)){
            for(ZipEntry e;(e=in.getNextEntry())!=null;){
                byte[] bytes=in.readAllBytes();
                if(e.getName().equals(name)){
                    if(found || edit==null)throw new IOException("Unexpected original entry "+name);
                    found=true;
                    byte[] changed=edit.apply(bytes);
                    if(changed==null)continue;
                    if(Arrays.equals(bytes,changed))throw new IOException("Mutation made no change to "+name);
                    bytes=changed;
                }
                put(out,e.getName(),bytes);
            }
            if(edit==null)put(out,name,addition);
            else if(!found)throw new IOException("Missing original entry "+name);
        }
        return buffer.toByteArray();
    }
    void change(String key,UnaryOperator<byte[]> edit,String reason) throws Exception {
        Files.write(copy,mutate(Files.readAllBytes(original),PREFIX+key,edit));
        check(reason);
    }
    static UnaryOperator<byte[]> replace(String from,String to){
        return bytes->new String(bytes,StandardCharsets.UTF_8).replace(from,to).getBytes(StandardCharsets.UTF_8);
    }
    // A changed JAR in the outer ZIP fails the build digest check first. Call
    // the same production parser on in-memory copies to test its deeper checks.
    void nested(Method verifier,Map<String,String> digests,String name,byte[] bytes,String reason) throws Exception {
        try{
            verifier.invoke(null,name,bytes,digests);
            if(reason!=null)throw new IOException("Accepted invalid JAR, expected "+reason);
        }catch(InvocationTargetException failure){
            if(reason==null || !(failure.getCause() instanceof IOException cause) || !cause.getMessage().equals(reason))
                throw failure;
            rejected++;
        }
    }
    void jars() throws Exception {
        var files=new LinkedHashMap<String,byte[]>();
        var digests=new HashMap<String,String>();
        for(String name:List.of(CORE,MOD,RUNTIME,SETUP)){
            byte[] bytes=Files.readAllBytes(Path.of(name.equals(CORE)?"build":"plugin-bridge/build",name));
            files.put(name,bytes);
            digests.put(name,HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)));
        }
        try(var loader=new URLClassLoader(new java.net.URL[]{classes.toUri().toURL()},ClassLoader.getPlatformClassLoader())){
            var verify=loader.loadClass("CheckServer").getDeclaredMethod("checkJar",String.class,byte[].class,Map.class);
            verify.setAccessible(true);
            for(String name:files.keySet())nested(verify,digests,name,files.get(name),null);
            // Use real Java 17 bytes, so the rejection must come from the class
            // allowlist even for test drivers sharing the runtime's package.
            byte[] extra=Files.readAllBytes(classes.resolve("CheckServer.class"));
            var foreign=Map.of(
                    CORE,List.of("dev/regionforgeprobe/FallingProbe.class","dev/regionforge/core/BootMixinsTest.class",
                            "dev/regionforge/mixin/ActorTravelMixin$Test/Helper.class"),
                    MOD,List.of("check/mod/ModWitness.class","dev/soil/runtime/PluginRuntime.class",
                            "dev/soil/api/ExamplePlugin.class"),
                    RUNTIME,List.of("dev/soil/runtime/InteractionTest.class","check/welcome/Welcome.class",
                            "org/bukkit/craftbukkit/entity/Other.class","META-INF/soil-adapters/worldedit/dev/soil/worldedit/SoilAdapter$Extra.class"),
                    SETUP,List.of("Setup$Plugin.class","Install.class"));
            for(var jar:foreign.entrySet())for(String item:jar.getValue())
                nested(verify,digests,jar.getKey(),mutate(files.get(jar.getKey()),item,null,extra),
                        "Unexpected project class "+jar.getKey()+" / "+item);
            String disguised="dev/soil/api/Soil$ExamplePlugin.class";
            nested(verify,digests,MOD,mutate(files.get(MOD),disguised,null,extra),"Wrong class path "+MOD+" / "+disguised);
            // Keep an authentic inner class but remove its host's reference.
            // Equal-length Latin-1 replacement preserves the class file's binary layout.
            nested(verify,digests,MOD,mutate(files.get(MOD),"dev/soil/api/Soil.class",b->
                    new String(b,StandardCharsets.ISO_8859_1).replace("dev/soil/api/Soil$Channel","dev/soil/api/Soix$Channel")
                            .getBytes(StandardCharsets.ISO_8859_1)),"Unexpected project class "+MOD+" / dev/soil/api/Soil$Channel.class");
            var indispensable=Map.of(
                    CORE,List.of("dev/regionforge/api/RegionScheduler.class","dev/regionforge/api/RegionScheduler$Commit.class",
                            "dev/regionforge/bootstrap/NativeRead.class",
                            "dev/regionforge/mixin/ActorPathMixin.class","dev/regionforge/runtime/ActorTicks$ProtectedFalling.class",
                            "dev/regionforge/runtime/ScheduledCallbacks$ProtectedGravity.class"),
                    MOD,List.of("dev/soil/api/Soil$BlockClick.class","dev/soil/api/Soil$Endpoint.class",
                            "dev/soil/api/Soil$PermissionLink.class","dev/soil/contract/Bridge$Interaction.class",
                            "dev/soil/contract/Bridge$Hit.class","dev/soil/contract/Bridge$Use.class","dev/soil/contract/Bridge$UseResult.class"),
                    RUNTIME,List.of("dev/soil/runtime/Interconnect.class","dev/soil/runtime/PlayerAdapter.class",
                            "org/bukkit/craftbukkit/entity/CraftHumanEntity.class","META-INF/soil-adapters/worldedit/dev/soil/worldedit/SoilAdapter$Native.class"));
            for(var jar:indispensable.entrySet())for(String item:jar.getValue())
                nested(verify,digests,jar.getKey(),mutate(files.get(jar.getKey()),item,b->null),
                        "Missing project class "+jar.getKey()+" / "+item);
            for(String name:List.of(CORE,MOD,RUNTIME,SETUP)) {
                String item=name.equals(SETUP)?"ServerSetup.class":indispensable.get(name).get(0);
                nested(verify,digests,name,mutate(files.get(name),item,b->MARKER),"Invalid Java 17 class "+name+" / "+item);
            }
            for(String name:List.of(CORE,MOD,RUNTIME)){
                byte[] original=files.get(name);
                for(String item:List.of("logs/latest.log",".env","world/region/r.0.0.mca"))
                    nested(verify,digests,name,mutate(original,item,null),"Unexpected project resource "+name+" / "+item);
                nested(verify,digests,name,mutate(original,"plugin.yml",null),"Unexpected nested member "+name+" / plugin.yml");
                nested(verify,digests,name,mutate(original,"extra.jar",null),"Unexpected nested member "+name+" / extra.jar");
            }
            for(String name:List.of(CORE,MOD)){
                byte[] original=files.get(name);
                nested(verify,digests,name,mutate(original,"META-INF/mods.toml",b->MARKER),"Resource differs "+name+" / META-INF/mods.toml");
                nested(verify,digests,name,mutate(original,"pack.mcmeta",b->null),"Missing project resources "+name+" / [pack.mcmeta]");
                nested(verify,digests,name,mutate(original,"META-INF/",b->MARKER),"Nonempty nested directory META-INF/");
                nested(verify,digests,name,mutate(original,"fernflower_abstract_parameter_names.txt",b->MARKER),
                        "Unexpected remapper metadata "+name);
            }
            nested(verify,digests,MOD,mutate(files.get(MOD),"soil-classpath.sha256",b->MARKER),"Bridge classpath differs");
            for(String key:List.of("authme.properties","authme-5.7.0.lock","authme-6.1.0-spigot-legacy.lock")){
                String item="META-INF/soil-profiles/"+key;
                nested(verify,digests,RUNTIME,mutate(files.get(RUNTIME),item,b->MARKER),"Resource differs "+RUNTIME+" / "+item);
            }
            nested(verify,digests,RUNTIME,mutate(files.get(RUNTIME),"META-INF/soil-adapters/worldedit/plugin.sha256",b->MARKER),
                    "WorldEdit adapter lock differs");
            nested(verify,digests,RUNTIME,mutate(files.get(RUNTIME),"META-INF/soil-adapters/cmilib/members.txt",b->MARKER),
                    "CMILib member map differs");
            nested(verify,digests,SETUP,mutate(files.get(SETUP),"Setup.class",b->null),"Incomplete server bootstrap");
            nested(verify,digests,SETUP,mutate(files.get(SETUP),"dependencies.lock",b->MARKER),"Bootstrap library list differs");
            nested(verify,digests,SETUP,mutate(files.get(SETUP),"server-files.sha256",b->MARKER),"Local setup would load different server files");
        }
        System.out.println("PASS four built JARs, "+rejected+" nested mutations rejected");
    }
    void run() throws Exception {
        Files.copy(original,copy);
        check(null);
        Path sibling=Files.write(copy.resolveSibling("extra.txt"),MARKER,StandardOpenOption.CREATE_NEW);
        check("Only "+ZIP+" may be published");
        Files.delete(sibling);
        for(String name:List.of("plugins/extra.jar","mods/soil-plugins-1.20.1-0.1.5.jar",
                "logs/latest.log","ops.json","world/level.dat",".regionforge-test-only","public-plugins.lock"))
            change(name,null,EXTRA+PREFIX+name);
        change("plugins/",bytes->MARKER,"plugins/ must be empty");
        change("plugins/",bytes->null,"Missing server files [plugins/]");
        change("eula.txt",replace("eula=false","eula=true"),"Unexpected content eula.txt");
        change("server.properties",replace("online-mode=true","online-mode=false"),"Unexpected content server.properties");
        change("server.properties",replace("server-ip=127.0.0.1","server-ip="),"Unexpected content server.properties");
        change("start.sh",replace("\n","\r\n"),"Shell script requires LF line endings");
        change("start.bat",replace("\r\n","\n"),"Batch file requires CRLF line endings");
        change("start.sh",bytes->MARKER,"Unexpected content start.sh");
        change("config/regionforge.properties",bytes->MARKER,"Modified parallel configuration");
        for(String name:List.of("mods/regionforge-1.20.1-0.5.9.jar","soil-libs/bridge/soil-plugins-1.20.1-0.1.5.jar",
                "soil-libs/soil-runtime-1.20.1-0.1.5.jar","regionforge-setup.jar")){
            String build=name.equals("regionforge-setup.jar")?"soil-server-setup.jar":Path.of(name).getFileName().toString();
            change(name,bytes->{byte[] altered=bytes.clone();altered[altered.length/2]^=1;return altered;},
                    "File outside tested build "+build);
        }
    }
    public static void main(String[] args) throws Exception {
        if(args.length==1 && args[0].equals("--help")){System.out.println(USAGE);return;}
        if(args.length!=1 || args[0].isBlank() || (args[0].startsWith("--")&&!args[0].equals("--jars")))
            throw new IllegalArgumentException(USAGE);
        Path source=null;
        if(!args[0].equals("--jars")){
            Path release=Path.of(args[0]).toRealPath();
            source=release.resolve(ZIP);
            try(var entries=Files.list(release)){
                if(!entries.toList().equals(List.of(source)) || !Files.isRegularFile(source,LinkOption.NOFOLLOW_LINKS))
                    throw new IOException("Expected one regular "+ZIP+" in the release directory");
            }
        }
        Path scratch=Files.createTempDirectory(Path.of("").toRealPath(),".check-server-test-");
        try{
            var test=new CheckServerTest(scratch,source);
            test.jars();
            if(source==null)return;
            test.rejected=0;
            test.run();
            if(Files.mismatch(source,test.original)!=-1)throw new IOException("Release changed during the test");
            System.out.println("PASS original copy accepted, "+test.rejected+" modified copies rejected, release unchanged");
        }finally{
            List<Path> paths;
            try(var tree=Files.walk(scratch)){paths=tree.sorted(Comparator.reverseOrder()).toList();}
            for(Path path:paths)Files.delete(path);
        }
    }
}
