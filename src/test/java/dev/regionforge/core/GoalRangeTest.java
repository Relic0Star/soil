package dev.regionforge.core;

import java.util.Random;

final class GoalRangeTest {
    private int checks;
    private void check(boolean ok) {
        if(!ok)throw new AssertionError("AI player candidate order or visibility changed");
        checks++;
    }
    int run() {
        Random random=new Random(7172026);
        int avoided=0;
        for (int sample=0;sample<120000;sample++) {
            double range=switch(sample%10){
                case 0 -> 0.0; case 1 -> -1.0; case 2 -> Double.NaN;
                case 3 -> Double.POSITIVE_INFINITY; case 4 -> 0.05;
                case 5 -> 10.0; case 6 -> 2.0;
                default -> random.nextDouble(0,128);
            };
            double edge=GoalRange.edge(range);
            double eye=random.nextDouble(-2,3);
            int full=-1,filtered=-1;
            double original=-1,selected=-1;
            for(int i=0;i<24;i++) {
                double extent=i<8?12:2048;
                double x=random.nextDouble(-extent,extent),z=random.nextDouble(-extent,extent),y=random.nextDouble(-extent,extent);
                if(i<2&&sample%4==0) { x=i==0?2:-2;z=0;y=0; }
                if(i==3&&range>0&&Double.isFinite(range)){x=range;y=0;z=0;}
                double visibility=i==3?1:random.nextDouble();
                double reach=Math.max(2,range*visibility);
                boolean visible=!(range>0 && x*x+y*y+z*z>reach*reach);
                boolean skipped=GoalRange.outside(edge,x,y,z);
                check(!skipped || !visible);
                if(skipped)avoided++;
                if(!visible||random.nextInt(5)==0)continue;
                double distance=x*x+(y-eye)*(y-eye)+z*z;
                if(original==-1 || distance<original) {full=i;original=distance;}
                if(!skipped&&(selected==-1 || distance<selected)){filtered=i;selected=distance;}
            }
            check(full==filtered && original==selected);
        }
        check(avoided>900000);
        check(!GoalRange.outside(GoalRange.edge(1),2,0,0));
        check(!GoalRange.outside(GoalRange.edge(10),0,-10,0));
        check(!GoalRange.outside(GoalRange.edge(Double.MAX_VALUE),0,Double.MAX_VALUE,0));
        // The padded cube includes exact ties, diagonals and unordered axes.
        // Visibility (including any Forge hooks) remains the original test's job.
        double edge=GoalRange.edge(10);
        check(!GoalRange.outside(edge,edge,edge,edge));
        double[] deltas={0,Double.NaN,Double.NEGATIVE_INFINITY,Double.POSITIVE_INFINITY,
                Math.nextDown(edge),edge,-edge,Math.nextUp(edge),-Math.nextUp(edge)};
        for(double dx:deltas)for(double dy:deltas)for(double dz:deltas){
            boolean old=Math.abs(dx)>edge || Math.abs(dz)>edge || Math.abs(dy)>edge;
            check((GoalRange.outsideAxis(edge,dx) || GoalRange.outsideAxis(edge,dz)
                    || GoalRange.outsideAxis(edge,dy))==old);
        }
        return checks;
    }
}
