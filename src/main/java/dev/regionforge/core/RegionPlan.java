package dev.regionforge.core;

import java.util.*;

/**
 * Frozen topology for one dimension and phase. Occupied cells that touch,
 * including diagonals, form one owner. Rebuilding at each barrier lets an
 * empty bridge split two owners immediately, without migrating live objects.
 */
public final class RegionPlan<T> {
    public record Group<T>(int cellX, int cellZ, List<T> items, long weight) {}
    private final int cellChunks;
    // Linear probing without boxing. The full signed pair remains the key.
    private Cell<?>[] cells=new Cell<?>[16];
    private int used;
    private final ArrayList<Cell<T>> owners=new ArrayList<>();
    private final ArrayList<T> values=new ArrayList<>();
    private Cell<T> previous;
    private boolean sealed;

    private static final class Cell<T> {
        final int x,z;
        Cell<T> parent=this;
        int size=1, count;
        long weight;
        ArrayList<T> items;

        Cell(int x,int z) { this.x=x;this.z=z; }
        Cell<T> root() {
            Cell<T> node=this;
            while(node!=node.parent){
                node.parent=node.parent.parent;
                node=node.parent;
            }
            return node;
        }
        void join(Cell<T> other) {
            Cell<T> a=root(),b=other.root();
            if(a==b)return;
            // Preserve the original root selection, including ties. The
            // representative feeds the deterministic random seed for a lane.
            if(a.size<b.size){Cell<T> tmp=a;a=b;b=tmp;}
            b.parent=a;
            a.size+=b.size;
            a.weight+=b.weight;
            a.count+=b.count;
        }
    }

    public RegionPlan(int cellChunks) {
        if(cellChunks<1 || cellChunks>1024)throw new IllegalArgumentException("cellChunks must be 1..1024");
        this.cellChunks=cellChunks;
    }

    public static long pack(int x,int z) { return (x & 0xffffffffL) | ((long)z << 32); }

    private static int slot(Cell<?>[] cells,int x,int z) {
        int h=x*0x9e3779b9+z*0x85ebca6b;
        int mask=cells.length-1;
        int i=(h ^ (h>>>16)) & mask;
        for(;;i=(i+1)&mask){
            var cell=cells[i];
            if(cell==null || cell.x==x && cell.z==z)return i;
        }
    }

    @SuppressWarnings("unchecked")
    private Cell<T> lookup(int x,int z) {
        return (Cell<T>)cells[slot(cells,x,z)];
    }

    private void insert(Cell<T> value) {
        if(used>=cells.length/2){
            if(cells.length==(1<<30))throw new IllegalStateException("Too many cells in one plan");
            var grown=new Cell<?>[cells.length*2];
            for(var c:cells)if(c!=null)grown[slot(grown,c.x,c.z)]=c;
            cells=grown;
        }
        cells[slot(cells,value.x,value.z)]=value;
        used++;
    }

    private Cell<T> cell(int x,int z) {
        Cell<T> last=previous;
        if(last!=null && last.x==x && last.z==z)return last;
        Cell<T> cell=lookup(x,z);
        if(cell==null){
            cell=new Cell<>(x,z);
            for(int dx=-1;dx<=1;dx++)for(int dz=-1;dz<=1;dz++){
                if(dx==0 && dz==0)continue;
                long nx=(long)x+dx,nz=(long)z+dz;
                if((int)nx!=nx || (int)nz!=nz)continue;
                Cell<T> neighbour=lookup((int)nx,(int)nz);
                if(neighbour!=null)cell.join(neighbour);
            }
            insert(cell);
        }
        previous=cell;
        return cell;
    }

    public void add(int chunkX,int chunkZ,int weight,T item) {
        if(sealed)throw new IllegalStateException("Region plan already sealed");
        if(weight<=0)throw new IllegalArgumentException("Non-positive weight");
        Objects.requireNonNull(item);
        var owner=cell(Math.floorDiv(chunkX,cellChunks),Math.floorDiv(chunkZ,cellChunks)).root();
        owner.count++;
        owner.weight+=weight;
        owners.add(owner);
        values.add(item);
    }

    /** A late bridge may have merged two previous owners. Resolve their
     * final root when filling each exact-size list in original input order. */
    public List<Group<T>> seal() {
        if(sealed)throw new IllegalStateException("Region plan already sealed");
        sealed=true;
        var groups=new ArrayList<Group<T>>();
        // The only mutable reference to each payload stays in its private
        // cell. Nothing can append again after this plan has been sealed.
        for(int i=0;i<owners.size();i++){
            var root=owners.get(i).root();
            if(root.items==null){
                root.items=new ArrayList<>(root.count);
                groups.add(new Group<>(root.x,root.z,Collections.unmodifiableList(root.items),root.weight));
            }
            root.items.add(values.get(i));
        }
        groups.sort(Comparator.<Group<T>>comparingLong(Group::weight).reversed());
        return List.copyOf(groups);
    }
}
