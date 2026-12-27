package dev.regionforge.core;
import java.util.*;
import java.util.concurrent.*;

final class BlockPagesTest {
    private int checks;
    private void check(boolean ok) { if(!ok)throw new AssertionError("page check "+checks);checks++; }
    int run() throws Exception {
        var owner=Thread.currentThread();
        var pages=new BlockPages(owner,true);
        check(pages.ownerEnabled());
        var workers=Executors.newFixedThreadPool(4);
        try {
            check(workers.submit(()->pages.open()==null && !pages.ownerEnabled()).get());
            var initial=pages.open();
            var old=initial.cells();
            var stale=new Object();
            var published=new CountDownLatch(1);
            var late=workers.submit(()->{published.await();initial.remember(old,161,stale);return initial.read(old,161);});
            initial.detach();
            var fresh=pages.open();
            var now=fresh.cells();
            var next=new Object();
            fresh.remember(now,161,next);
            published.countDown();
            check(late.get(3,TimeUnit.SECONDS)==stale);
            check(initial.cells()==null&&now!=old&&fresh.read(now,161)==next);
            for(int i=0;i<BlockPages.SIZE;i++)check(i==161||fresh.read(now,i)==null);
            for(int i=2;i<BlockPages.BUDGET;i++)check(pages.open()!=null);
            check(pages.open()==null);
            pages.tick();
            var all=new ArrayDeque<BlockPages.Page>();
            for(int i=0;i<BlockPages.CAPACITY*2;i++){
                if(i%BlockPages.BUDGET==0)pages.tick();
                var page=pages.open();
                check(page!=null);
                all.add(page);
                if(all.size()>BlockPages.CAPACITY)check(all.remove().cells()==null);
            }
            check(fresh.cells()==null);
            for(var page:all)check(page.cells()!=null);
            var live=all.getLast();
            var arr=live.cells();
            var ids=new Object[BlockPages.SIZE];
            Arrays.setAll(ids,i->new Object());
            var tasks=new ArrayList<Future<?>>();
            for(int k=0;k<4;k++){
                int start=k;
                tasks.add(workers.submit(()->{
                    for(int n=0;n<4;n++)for(int j=0;j<BlockPages.SIZE;j++){
                        int i=(start*1337+j)&4095;
                        Object x=live.read(arr,i);
                        if(x==null)live.remember(arr,i,ids[i]);
                        else if(x!=ids[i])throw new AssertionError("wrong palette instance");
                    }
                }));
            }
            for(var f:tasks)f.get(5,TimeUnit.SECONDS);
            for(int i=0;i<BlockPages.SIZE;i++)check(live.read(arr,i)==ids[i]);
            check(pages.status().contains("blockPageReused=1 "));
            pages.setEnabled(false);
            check(!pages.ownerEnabled()&&pages.open()==null);
            for(var page:all)check(page.cells()==null);
            pages.setEnabled(true);
            check(pages.open().cells()[161]==null);
            var defaults=Settings.parse(new Properties(),8);
            check(defaults.blockPages() && !Settings.disabled().blockPages());
            var ops=new Properties();ops.setProperty("block-page-cache","false");
            check(!Settings.parse(ops,8).blockPages());
        } finally { workers.shutdownNow(); }
        return checks;
    }
}
