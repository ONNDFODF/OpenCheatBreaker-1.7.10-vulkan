package yt.ren.astatine;

// 由 Native.kt 机械转换而来。上游是 Kotlin object + external fun，
// 这里等价展开成 static native 方法：符号名 Java_yt_ren_astatine_Native_<name> 与 native 侧一致。
public final class Native {
    private Native() {
    }
    public static native void initialize(long window, long getInstanceExtensions, long createSurface, long destroySurface, long getInstanceProcAddr, long windowSize, long nativeWindow, boolean validation, String cacheFile);
    public static native void setAnisotropy(int level);
    public static native void shutdown();
    public static native long streamAddress();
    public static native void flush();
    public static native void terrainGreedy(boolean on);
    public static native boolean terrainGreedyPossible();
    public static native void allowDirect();
    public static native void latencyWait();
    public static native void present();
    public static native void setVsync(boolean enabled);
    public static native void setReplayRendering(boolean on);
    public static native void beginCapture();
    public static native void endCapture();
    public static native String deviceName();
    public static native int vendorId();
    public static native long borrowCommands();
    public static native void externalPass(boolean inside);
    public static native void renderThread(boolean enabled);
    public static native void irisDrawState(int stage, int flags);
    public static native long presentedFrames();
    /** 实际拿到窗口 image 并提交 present 的累计帧数（被 PRESENT_DEFER 跳过 present 的帧不计入）。 */
    public static native long shownFrames();
    public static native int framesInFlight();
    public static native long[] vulkanHandles();
    public static native String[] vulkanInstanceExtensions();
    public static native String[] vulkanDeviceExtensions();
    public static native String[] vulkanDeviceFeatures();
    public static native int maxColorAttachments();
    public static native boolean tessellationShaders();
    public static native boolean shaderStores();
    public static native int apiVersion();
    public static native int maxTextureSize();
    public static native int driverVersion();
    public static native boolean gpuTimestamps();
    public static native long gpuTime();
    public static native int registerLayout(long elements, int count, int vertexSize);
    public static native void draw(int layout, int mode, long source, int count, boolean vertexColour);
    public static native void drawMesh(long mesh, int mode, boolean vertexColour);

    /** luka: 从 mesh 自己的起点一次提交 count 个顶点（display list 合并用）。 */
    public static native void drawMeshRange(long mesh, int mode, boolean vertexColour, int count);

    /** luka: previous 与 next 同 pool 相邻时返回「从 first 起算」的合并顶点数，否则 -1。 */
    public static native long meshMerge(long first, long previous, long next);
    public static native long uploadMesh(int layout, long source, int count);
    public static native long textureCreate();
    public static native void textureAllocate(long texture, int width, int height, int levels);
    public static native void textureUpload(long texture, int level, int x, int y, int width, int height, long source);
    public static native void textureAllocateActive(int width, int height);
    public static native void textureUploadActive(int level, int x, int y, int width, int height, long source);
    public static native void textureDetach(long texture);
    public static native void textureCompanions(long texture, long normals, long specular);
    public static native int textureWidth(long texture);
    public static native int textureHeight(long texture);
    public static native long activeTexture();
    public static native void readTexture(long texture, long destination);
    public static native long readbackBegin(long texture, int x, int y, int width, int height);
    public static native boolean readbackFinish(long ticket, int format, int alignment, long destination);
    public static native void copyFromTarget(int level, int destinationX, int destinationY, int x, int y, int width, int height);
    public static native long framebufferCreate(int width, int height, boolean depth);
    public static native long framebufferCreateFloat(int width, int height);
    public static native void framebufferRelease(long framebuffer);
    public static native boolean framebufferBlit(long framebuffer, int width, int height);
    public static native void framebufferCopy(long source, long destination, int sourceX0, int sourceY0, int sourceX1, int sourceY1, int destinationX0, int destinationY0, int destinationX1, int destinationY1, boolean linear);
    public static native void renderScaleBegin(long framebuffer, int percent, boolean nearest);
    public static native void renderScaleEnd();
    public static native int programCreate(String vertex, String fragment);
    public static native String programLog();
    public static native boolean directPossible();
    public static native long framebufferTexture(long framebuffer);
    public static native long[] framebufferImages(long framebuffer);
    public static native long[] textureImage(long texture);
    public static native long textureImageHandle(long texture);
    public static native long textureSampler(long texture);
    public static native long[] drawBuffers();
    public static native int[] layoutAttributes(int layout);
    public static native int meshLayout(long mesh);
    public static native int terrainLayout();
    public static native int textureSampling(long texture);
    public static native void getMatrix(int name, long destination);
    public static native void getViewport(long destination);
    public static native void terrainTables(long blocks, long models, int modelWords, long sprites, boolean ambientOcclusion, boolean alternatives, boolean sky, long packIds, float ambientOcclusionLevel, boolean directionalShading, boolean separateAo, long ctmSprites, int ctmCount);
    public static native void terrainConfigure(int viewDistance);
    public static native void terrainClear();
    public static native void terrainMarkDirty(int minX, int minY, int minZ, int maxX, int maxY, int maxZ, boolean important);
    public static native void terrainSetup(double x, double y, double z, double eyeHeight, int frame, int lookFace, boolean smartCull, boolean spectator, boolean cameraInOpaque, boolean frustumCull);
    public static native int terrainVisibleCount();
    public static native long terrainVisibleAddress();
    public static native int terrainSchedule(long out, int max);
    public static native void terrainAbort(int x, int y, int z, int version);
    public static native long terrainSnapshot();
    public static native void terrainRelease(long snapshot);
    public static native long terrainDirtySequence();
    public static native int terrainSnapshotClones(long snapshot, int x, int y, int z, int present);
    public static native void terrainSnapshotCommit(long snapshot, int copied, int sky);
    public static native void terrainSnapshotCopyClones(long snapshot);
    public static native void terrainSnapshotExtras(long snapshot, float[] data, int count);
    public static native boolean setFlag(String name, int value);
    public static native String describeFlags();
    public static native void terrainBuild(long snapshot);
    public static native void terrainBuildCaptured(int x, int y, int z, int version, boolean urgent, long sequence, long data, long counts, long opaque, int opaqueCount);
    /** 已确认全空气的 section：直接落地「空几何」结果，跳过 mesher。 */
    public static native void terrainSkipEmpty(int x, int y, int z, int version, boolean urgent);
    public static native int terrainUpload(long budget, long budgetNanos);
    public static native int terrainSort(int limit);
    public static native int terrainDraw(int layer);
    public static native void terrainReserve(int layer);
    public static native void terrainShadowView(long view, double x, double y, double z);
    public static native void terrainShadowViewEnd();
    public static native String terrainDebug();
}
