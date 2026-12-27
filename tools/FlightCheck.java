import java.nio.file.*;
import java.util.*;
import jdk.jfr.consumer.*;

/**
 * Read a private, local JFR after the disposable server has stopped.
 * Export only counts for RegionForge threads. No JVM arguments, environment,
 * user paths, source lines or unrelated stack traces are copied into the report.
 */
class FlightCheck {
    private static final class Worker {
        int samples, visits, ticks, mobs, cpu;
    }
    private static String name(RecordedEvent e, String key) {
        RecordedThread t=e.getThread(key);
        return t==null || t.getJavaName()==null ? "" : t.getJavaName();
    }
    public static void main(String[] args) throws Exception {
        if (args.length!=1) throw new IllegalArgumentException("Expected one JFR file");
        Map<String,Worker> stats=new TreeMap<>();
        Map<Long,Set<String>> windows=new HashMap<>();
        try(var file=new RecordingFile(Path.of(args[0]))) {
            while(file.hasMoreEvents()) {
                var e=file.readEvent();
                var kind=e.getEventType().getName();
                boolean load=kind.equals("jdk.ThreadCPULoad");
                if (!load && !kind.equals("jdk.ExecutionSample")) continue;
                String label=name(e,load?"eventThread":"sampledThread");
                if(!label.matches("RegionForge-Region-[0-9]+")) continue;
                var w=stats.computeIfAbsent(label,k->new Worker());
                if(load) {
                    if(e.getFloat("user")+e.getFloat("system")>0) w.cpu++;
                    continue;
                }
                var stack=e.getStackTrace();
                if (stack==null) continue;
                w.samples++;
                boolean visit=false, tick=false, mob=false;
                for(var frame:stack.getFrames()) {
                    var method=frame.getMethod();
                    if(method==null)continue;
                    var type=method.getType().getName();
                    if(type.equals("dev.regionforge.runtime.ActorTicks") && method.getName().equals("visit"))visit=true;
                    if(type.equals("net.minecraft.server.level.ServerLevel") && method.getName().equals("m_8647_"))tick=true;
                    if(type.equals("net.minecraft.world.entity.LivingEntity") || type.equals("net.minecraft.world.entity.Mob")
                            || type.startsWith("net.minecraft.world.entity.animal."))mob=true;
                }
                if(visit) w.visits++;
                if(visit&&tick) w.ticks++;
                if(visit&&tick&&mob) {
                    w.mobs++;
                    windows.computeIfAbsent(e.getStartTime().toEpochMilli()/50,k->new HashSet<>()).add(label);
                }
            }
        }
        var result=new StringJoiner(",","[","]");
        int qualified=0,mobs=0;
        for(var e:stats.entrySet()) {
            var w=e.getValue();
            if(w.cpu>0 && w.mobs>0)qualified++;
            mobs+=w.mobs;
            result.add("{\"thread\":\""+e.getKey()+"\",\"executionSamples\":"+w.samples+",\"visits\":"+w.visits
                    +",\"tickNonPassenger\":"+w.ticks+",\"livingTicks\":"+w.mobs+",\"positiveCpuSamples\":"+w.cpu+"}");
        }
        long parallel=windows.values().stream().filter(w->w.size()>1).count();
        int peak=windows.values().stream().mapToInt(Set::size).max().orElse(0);
        System.out.println("{\"workers\":"+result+",\"qualified\":"+qualified+",\"livingSamples\":"+mobs
                +",\"windowsWithSeveralWorkers\":"+parallel+",\"peakIn50ms\":"+peak+"}");
    }
}
