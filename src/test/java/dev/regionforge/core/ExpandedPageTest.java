package dev.regionforge.core;

import java.util.Properties;

/** Compare the same working set under both bounds with the same tick budget. */
final class ExpandedPageTest {
    private int checks;
    private void check(boolean ok) {
        if(!ok)throw new AssertionError("expanded page check "+checks);
        checks++;
    }
    private static long field(BlockPages pool,String name) {
        for(String token:pool.status().split(" "))if(token.startsWith(name+"="))
            return Long.parseLong(token.substring(name.length()+1));
        throw new AssertionError("missing "+name);
    }

    private void scan(boolean large,boolean protect) {
        var pool=new BlockPages(Thread.currentThread(),true,protect,large);
        int limit=large?2048:512;
        check(field(pool,"blockPageLimit")==limit);
        var table=new BlockPages.Page[1024];
        int hits=0;
        for(int pass=0;pass<3;pass++){
            for(int i=0;i<table.length;i++){
                if(i%BlockPages.BUDGET==0)pool.tick();
                var old=table[i];
                int slot=(i*31)&4095;
                if(old!=null&&old.cells()!=null){
                    hits++;
                    check(Integer.valueOf(i).equals(old.read(old.cells(),slot)));
                }else{
                    var page=table[i]=pool.open();
                    check(page!=null);
                    check(page.read(page.cells(),slot)==null);
                    page.remember(page.cells(),slot,i);
                }
            }
            check(field(pool,"blockPageLive")==Math.min(limit,table.length));
        }
        check(hits==(large?2048:0));
        check(field(pool,"blockPageCreated")==3072-hits);
        check(field(pool,"blockPageReused")== (large?1024:0));
        pool.setEnabled(false);
        check(field(pool,"blockPageLive")==0&&pool.open()==null);
        for(var p:table)check(p.cells()==null);
    }

    private void wrap() {
        var pool=new BlockPages(Thread.currentThread(),true,true,true);
        var initial=new BlockPages.Page[2048];
        for(int i=0;i<initial.length;i++){
            if(i%16==0)pool.tick();
            var page=initial[i]=pool.open();
            check(page!=null);
            page.remember(page.cells(),19,i);
            if(i%16==15)check(pool.open()==null);
        }
        check(field(pool,"blockPageLive")==2048&&field(pool,"blockPageEvicted")==0);
        var stale=initial[0].cells();
        pool.tick();
        var replacement=pool.open();
        initial[0].remember(stale,19,55);
        check(initial[0].cells()==null&&replacement.read(replacement.cells(),19)==null);
        check(field(pool,"blockPageEvicted")==1);
        // Force a rotating mix of hot and untouched pages over two wraps.
        for(int round=0;round<256;round++){
            pool.tick();
            for(int i=1;i<initial.length;i+=29){
                var p=initial[i];
                if(p.cells()!=null&&!Integer.valueOf(i).equals(p.read(p.cells(),19)))
                    throw new AssertionError("changed entry "+i);
            }
            long probes=field(pool,"blockPageCreated")+field(pool,"blockPageSaved");
            for(int i=0;i<18;i++)pool.open();
            check(field(pool,"blockPageCreated")+field(pool,"blockPageSaved")-probes==16);
            check(field(pool,"blockPageLive")==2048);
        }
        check(field(pool,"blockPageSaved")>0);
        pool.setEnabled(false);
        for(var p:initial)check(p.cells()==null);
        check(replacement.cells()==null);
        pool.setEnabled(true);
        check(pool.open()!=null&&field(pool,"blockPageLive")==1);
    }

    int run() {
        var config=new Properties();
        check(!Settings.parse(config,8).expandedPages());
        check(!Settings.disabled().expandedPages());
        config.setProperty("expanded-block-cache","true");
        check(Settings.parse(config,8).expandedPages());
        config.setProperty("expanded-block-cache","inherit");
        try { Settings.parse(config,8);throw new AssertionError("invalid flag"); }
        catch(IllegalArgumentException expected){check(expected.getMessage().contains("expanded-block-cache"));}
        for(boolean protect:new boolean[]{false,true}){
            scan(false,protect);
            scan(true,protect);
        }
        wrap();
        System.out.println("PASS expanded page bounds, 1024-section working set, fixed budget and retirement");
        return checks;
    }

    public static void main(String[] args) {
        System.out.println("checks "+new ExpandedPageTest().run());
    }
}
