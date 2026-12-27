import net.minecraftforge.srgutils.IMappingFile;

import java.io.File;
import java.nio.file.Path;

/** Derive a local SRG -> official mapping from the files produced by --installServer. */
class Names {
    public static void main(String[] args) throws Exception {
        var merged = IMappingFile.load(new File(args[0]));
        var names = IMappingFile.load(new File(args[1]));
        merged.reverse().chain(names.reverse()).write(Path.of(args[2]), IMappingFile.Format.TSRG2, false);
    }
}
