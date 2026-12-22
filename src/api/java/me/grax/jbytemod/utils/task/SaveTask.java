package me.grax.jbytemod.utils.task;

import de.xbrowniecodez.jbytemod.JByteMod;
import me.grax.jbytemod.JarArchive;
import javax.swing.SwingWorker;
import java.io.File;

public class SaveTask extends SwingWorker<Void, Integer> {
    public SaveTask(JByteMod jbm, File output, JarArchive file) {}
    @Override protected Void doInBackground() { return null; }
}
