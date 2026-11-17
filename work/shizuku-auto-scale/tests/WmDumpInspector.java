package dev.deepal.toolbox.autoscale;

import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;

/** Host diagnostic for an explicitly owned QA dump; never installed in the production jar. */
public final class WmDumpInspector {
    public static void main(String[] args)throws Exception {
        if(args.length!=2)throw new IllegalArgumentException("Owned WM proto path and task id required");
        WmProto.Task t=WmProto.read(Files.readAllBytes(Paths.get(args[0]))).get(Integer.parseInt(args[1]));
        if(t==null){System.out.println("Task absent from complete WM tree");return;}
        System.out.println("task="+t.id+" serverHash="+t.hash+" user="+t.user+" display="+t.display);
        System.out.println("requested[density,widthDp,heightDp,smallestDp]="+Arrays.toString(t.raw));
        System.out.println("effectiveDensity="+t.density+" appPixels="+t.widthPx+"x"+t.heightPx);
        System.out.println("stableDp="+t.widthDp+"x"+t.heightDp+" smallestDp="+t.smallestDp);
    }
}
