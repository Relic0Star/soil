package dev.regionforge.core;

/** Deterministic pressure on the real cache. No timings and no game objects.
 * In each sweep, fill one cell of every new page. A second access to a cell
 * is required to earn protection. Scanning, allocation and retention are bounded. */
final class PageRetentionTest {
    private int checks;
    private void check(boolean v) { if (!v) throw new AssertionError("page retention #"+checks); checks++; }
    private static long value(BlockPages p,String name) {
        for(String field:p.status().split(" "))if(field.startsWith(name+"="))
            return Long.parseLong(field.substring(name.length()+1));
        throw new AssertionError("missing "+name);
    }
    private static BlockPages.Page[] fill(BlockPages p) {
        var pages=new BlockPages.Page[BlockPages.CAPACITY];
        for(int i=0;i<pages.length;i++){
            if(i%BlockPages.BUDGET==0)p.tick();
            pages[i]=p.open();
            var a=pages[i].cells();
            pages[i].remember(a,93,i);
        }
        return pages;
    }
    private static void hit(BlockPages.Page p,int id) {
        var cells=p.cells();
        if(cells!=null&&!Integer.valueOf(id).equals(p.read(cells,93)))throw new AssertionError("stale state");
    }
    private int runTrace(boolean protect,boolean rotating) {
        var pool=new BlockPages(Thread.currentThread(),true,protect);
        var first=fill(pool);
        int retained=0;
        for(int t=0;t<64;t++){
            pool.tick();
            if(!rotating||t<16)for(int i=0;i<first.length;i+=2)hit(first[i],i);
            long cost=value(pool,"blockPageCreated")+value(pool,"blockPageSaved");
            for(int i=0;i<50;i++)pool.open();
            check(value(pool,"blockPageCreated")+value(pool,"blockPageSaved")-cost==BlockPages.BUDGET);
            check(value(pool,"blockPageLive")==BlockPages.CAPACITY);
            if(t==31)for(var page:first)if(page.cells()!=null)retained++;
        }
        if(rotating||!protect)for(var page:first)check(page.cells()==null);
        else {
            for(int i=0;i<first.length;i++)check((first[i].cells()!=null)==((i&1)==0));
            check(value(pool,"blockPageSaved")==512);
            check(value(pool,"blockPageCreated")==1024);
        }
        check(protect||value(pool,"blockPageSaved")==0);
        pool.setEnabled(false);
        for(var page:first)check(page.cells()==null);
        return retained;
    }
    int run() {
        check(Settings.parse(new java.util.Properties(),8).retainPages());
        check(!Settings.disabled().retainPages());
        var opt=new java.util.Properties();
        opt.setProperty("protect-hot-pages","false");
        check(!Settings.parse(opt,8).retainPages()&&Settings.parse(opt,8).blockPages());
        check(runTrace(false,false)==0);
        check(runTrace(true,false)==256);
        check(runTrace(true,true)<192);
        var pool=new BlockPages(Thread.currentThread(),true,true);
        var pages=fill(pool);
        for(int i=0;i<pages.length;i++)hit(pages[i],i);
        pages[0].detach();
        for(int t=0;t<32;t++){
            pool.tick();
            for(int i=0;i<pages.length;i++)hit(pages[i],i);
            int made=0;
            for(int j=0;j<16;j++)if(pool.open()!=null)made++;
            check(made>=1);
            check(made<=2);
        }
        check(value(pool,"blockPageSaved")==472);
        check(value(pool,"blockPageEvicted")==39);
        check(value(pool,"blockPageLive")==512);
        check(value(pool,"blockPageReused")==472);
        for(int t=0;t<32;t++){pool.tick();for(int j=0;j<16;j++)pool.open();}
        // The first 96 slots aged before the last hit and can be saved
        // once more. The other 416 have already lost their references.
        for(int i=96;i<pages.length;i++)check(pages[i].cells()==null);
        check(pages[1].cells()!=null);
        for(int t=0;t<6;t++){pool.tick();for(int j=0;j<16;j++)pool.open();}
        // Without another hit the residual references must expire too.
        for(var page:pages)check(page.cells()==null);
        pool.setEnabled(false);
        check(value(pool,"blockPageLive")==0);
        pool.setEnabled(true);
        check(pool.open()!=null&&value(pool,"blockPageLive")==1);
        return checks;
    }
    public static void main(String[] args) {
        System.out.println("PASS "+new PageRetentionTest().run()+" page retention assertions");
    }
}
