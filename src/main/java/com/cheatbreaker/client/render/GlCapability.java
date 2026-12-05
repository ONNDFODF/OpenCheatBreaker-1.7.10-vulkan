package com.cheatbreaker.client.render;

import yt.ren.astatine.compat.GLCompat;

import org.lwjgl.opengl.GL11;

public class GlCapability {
    public boolean enabled = false;
    public int capability;

    public void disable() {
        this.setEnabled(false);
    }

    public void enable() {
        this.setEnabled(true);
    }

    public GlCapability(int n) {
        this.capability = n;
    }

    public void setEnabled(boolean flag) {
        if (flag != this.enabled) {
            this.enabled = flag;
            if (flag) {
                GLCompat.glEnable(this.capability);
            } else {
                GLCompat.glDisable(this.capability);
            }
        }
    }
}
