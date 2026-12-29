package cheatcheck.core;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/** A file or folder. Android's folder picker gives no real paths, so the scanner uses this instead of File. */
public interface Source {
    String name();
    String key();
    boolean isDir();
    long size();
    long modified();
    List<Source> children();
    InputStream open() throws IOException;

    final class OnDisk implements Source {
        private final File f;

        public OnDisk(File f) {
            this.f = f;
        }

        public String name() { return f.getName(); }
        public String key() { return f.getPath(); }
        public boolean isDir() { return f.isDirectory(); }
        public long size() { return f.length(); }
        public long modified() { return f.lastModified(); }
        public InputStream open() throws IOException { return new FileInputStream(f); }

        public List<Source> children() {
            List<Source> out = new ArrayList<Source>();
            File[] list = f.listFiles();
            if (list != null) {
                for (File c : list) {
                    // A link that points elsewhere could lead outside the folders the player agreed to.
                    try {
                        File real = new File(f.getCanonicalFile(), c.getName());
                        if (!real.getCanonicalFile().getName().equalsIgnoreCase(c.getName())
                                || !real.getCanonicalFile().getParentFile().equals(f.getCanonicalFile())) continue;
                    } catch (IOException e) {
                        continue;
                    }
                    out.add(new OnDisk(c));
                }
            }
            return out;
        }
    }
}
