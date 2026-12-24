package cn.oleda.find;

import org.junit.jupiter.api.Test;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CancellationException;
import static org.junit.jupiter.api.Assertions.*;

class BiomeSearchBudgetTest {
    @Test void remoteRareBiomeScansRunsInsteadOfRevisitingGridInteriors() {
        var rows = new ArrayList<int[]>();
        for (int z=0;z<6000;z++) rows.add(z==5999 ? new int[]{0,5999,1,1} : new int[]{0,6000});
        var grid = new WorldgenData.BiomeGrid(0,0,5999,5999,1,List.of("common","rare"),rows,6000);
        assertTimeoutPreemptively(Duration.ofMillis(500), () ->
                assertEquals(new WorldgenData.BiomeRec("rare",5999,5999),grid.nearest("rare",0,0,false)));
    }

    @Test void nearestRunsMatchExhaustiveSearchIncludingTiesAndOuterExclusion() {
        var random = new Random(411);
        int size=40, step=3000, min=-60000;
        var rows=new ArrayList<int[]>();
        for(int z=0;z<size;z++) {
            var runs=new ArrayList<Integer>();int last=-1,n=0;
            for(int x=0;x<size;x++) {int id=random.nextInt(3);if(id==last)n++;else{if(n>0){runs.add(last);runs.add(n);}last=id;n=1;}}
            runs.add(last);runs.add(n);rows.add(runs.stream().mapToInt(Integer::intValue).toArray());
        }
        var grid=new WorldgenData.BiomeGrid(min,min,min+(size-1)*step,min+(size-1)*step,step,List.of("a","b","c"),rows,size);
        for(boolean outer:List.of(false,true))for(int i=0;i<30;i++) {
            int ox=random.nextInt(200000)-100000,oz=random.nextInt(200000)-100000;
            var expected=new ArrayList<WorldgenData.BiomeRec>();
            for(int z=0;z<size;z++)for(int x=0;x<size;x++){
                int px=min+x*step,pz=min+z*step;
                if(outer&&Math.abs(px)<=35000&&Math.abs(pz)<=35000)continue;
                if("b".equals(grid.biomeNameAt(px,pz)))expected.add(new WorldgenData.BiomeRec("b",px,pz));
            }
            expected.sort(Comparator.comparingLong((WorldgenData.BiomeRec p)->sq(p.x()-ox)+sq(p.z()-oz)).thenComparingInt(WorldgenData.BiomeRec::x).thenComparingInt(WorldgenData.BiomeRec::z).thenComparing(WorldgenData.BiomeRec::id));
            assertEquals(expected.stream().limit(12).toList(),grid.nearest(List.of("b"),ox,oz,outer,12));
        }
    }
    private static long sq(long x){return x*x;}
}
