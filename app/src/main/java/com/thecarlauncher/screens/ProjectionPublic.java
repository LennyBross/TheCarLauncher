package com.thecarlauncher.screens;

import android.content.Context;

/** Public door to the chosen Android Auto / projection app, for modules outside this package (SENTINEL). */
public final class ProjectionPublic {
    public static String find(Context c) { return Projection.find(c); }
    private ProjectionPublic() { }
}
