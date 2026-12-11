package yt.ren.astatine.compat;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.ShortBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import yt.ren.astatine.memory.Memory;
import net.irisshaders.iris.uniforms.CapturedRenderingState;
import yt.ren.astatine.Native;
import yt.ren.astatine.shaderpack.Shaderpacks;
import yt.ren.astatine.shaderpack.WorldDraws;
import yt.ren.astatine.render.GL;
import yt.ren.astatine.render.GLCapabilities;
import yt.ren.astatine.render.GLState;

/**
 * OpenGL entry points for mods that call LWJGL directly. There is no OpenGL context under this renderer, so
 * {@link GLCompatPlugin} rewrites LWJGL's GL classes: a public static method here with the same name and descriptor
 * as a GL method replaces it, and every other GL method becomes a no-op returning zero, so no call can reach a missing
 * driver and abort the JVM. Custom GLSL shaders and raw framebuffers are therefore inert, not translated.
 *
 * <p>Everything here runs on the game thread, the same thread that writes the renderer's command stream.
 */
public final class GLCompat {
	private static final int STRIDE = 28;

	private GLCompat() {
	}

	// ---- capabilities and fixed state ----

	public static void glEnable(int capability) {
		GL.enable(capability);
	}

	public static void glDisable(int capability) {
		GL.disable(capability);
	}

	public static boolean glIsEnabled(int capability) {
		return GL.isEnabled(capability);
	}

	public static void glBlendEquation(int mode) {
		GL.blendEquation(mode == 0x8008); // GL_MAX; other equations are treated as add
	}

	public static void glBlendFunc(int source, int destination) {
		GL.blendFunc(source, destination, source, destination);
	}

	public static void glBlendFuncSeparate(int sourceColor, int destinationColor, int sourceAlpha, int destinationAlpha) {
		GL.blendFunc(sourceColor, destinationColor, sourceAlpha, destinationAlpha);
	}

	public static void glAlphaFunc(int function, float reference) {
		GL.alphaFunc(function, reference);
	}

	public static void glDepthMask(boolean mask) {
		GL.depthMask(mask);
	}

	public static void glDepthFunc(int function) {
		GL.depthFunc(function);
	}

	public static void glColorMask(boolean red, boolean green, boolean blue, boolean alpha) {
		GL.colorMask(red, green, blue, alpha);
	}

	public static void glCullFace(int face) {
		GL.cullFace(face);
	}

	public static void glPolygonOffset(float factor, float units) {
		GL.polygonOffset(factor, units);
	}

	public static void glShadeModel(int mode) {
		GL.shadeModel(mode);
	}

	public static void glViewport(int x, int y, int width, int height) {
		GL.viewport(x, y, width, height);
	}

	public static void glScissor(int x, int y, int width, int height) {
		GL.scissor(x, y, width, height);
	}

	public static void glLineWidth(float width) {
		GL.lineWidth(width);
	}

	public static void glClear(int mask) {
		GL.clear(mask);
	}

	public static void glClearColor(float red, float green, float blue, float alpha) {
		GL.clearColor(red, green, blue, alpha);
	}

	public static void glClearDepth(double depth) {
		GL.clearDepth((float) depth);
	}

	public static void glPushAttrib(int mask) {
		GL.pushAttributes(mask);
	}

	public static void glPopAttrib() {
		GL.popAttributes();
	}

	// ---- current vertex attributes ----

	public static void glColor4f(float red, float green, float blue, float alpha) {
		GL.color(red, green, blue, alpha);
	}

	public static void glColor3f(float red, float green, float blue) {
		GL.color(red, green, blue, 1f);
	}

	public static void glColor4d(double red, double green, double blue, double alpha) {
		GL.color((float) red, (float) green, (float) blue, (float) alpha);
	}

	public static void glColor3d(double red, double green, double blue) {
		GL.color((float) red, (float) green, (float) blue, 1f);
	}

	public static void glColor4ub(byte red, byte green, byte blue, byte alpha) {
		GL.color((red & 255) / 255f, (green & 255) / 255f, (blue & 255) / 255f, (alpha & 255) / 255f);
	}

	public static void glNormal3f(float x, float y, float z) {
		GL.normal(x, y, z);
	}

	public static void glTexCoord2f(float s, float t) {
		currentS = s;
		currentT = t;
		if (!inBegin) GL.texCoord(0, s, t);
	}

	public static void glTexCoord2d(double s, double t) {
		glTexCoord2f((float) s, (float) t);
	}

	public static void glMultiTexCoord2f(int unit, float s, float t) {
		GL.texCoord(unit & 7, s, t);
	}

	// ---- matrices ----

	public static void glMatrixMode(int mode) {
		GL.matrixMode(mode);
	}

	public static void glLoadIdentity() {
		GL.loadIdentity();
	}

	public static void glPushMatrix() {
		GL.pushMatrix();
	}

	public static void glPopMatrix() {
		GL.popMatrix();
	}

	public static void glTranslatef(float x, float y, float z) {
		GL.translate(x, y, z);
	}

	public static void glTranslated(double x, double y, double z) {
		GL.translate((float) x, (float) y, (float) z);
	}

	public static void glScalef(float x, float y, float z) {
		GL.scale(x, y, z);
	}

	public static void glScaled(double x, double y, double z) {
		GL.scale((float) x, (float) y, (float) z);
	}

	public static void glRotatef(float angle, float x, float y, float z) {
		GL.rotate(angle, x, y, z);
	}

	public static void glRotated(double angle, double x, double y, double z) {
		GL.rotate((float) angle, (float) x, (float) y, (float) z);
	}

	public static void glOrtho(double left, double right, double bottom, double top, double near, double far) {
		GL.ortho((float) left, (float) right, (float) bottom, (float) top, (float) near, (float) far);
	}

	public static void glMultMatrix(FloatBuffer matrix) {
		GL.multMatrix(Memory.address(matrix));
	}

	public static void glMultMatrixf(FloatBuffer matrix) {
		GL.multMatrix(Memory.address(matrix));
	}

	// ---- textures ----

	public static void glActiveTexture(int unit) {
		GL.activeTexture(unit - 0x84C0); // the renderer takes a plain unit index, GL passes GL_TEXTURE0 + index
	}

	public static void glBindTexture(int target, int name) {
		GL.bindTexture(TextureNames.handle(name));
	}

	public static void glTexParameteri(int target, int name, int value) {
		glTexParameterf(target, name, value);
	}

	public static void glTexParameterf(int target, int name, float value) {
		TEXTURES.computeIfAbsent(TextureNames.current(), key -> new Tex()).parameters.put(name, value);
		GL.textureParameter(name, value);
	}

	public static void glCopyTexSubImage2D(int target, int level, int destinationX, int destinationY, int x, int y, int width, int height) {
		// luka: OpenGL copies from the read framebuffer; the renderer copies from the target it draws into
		long draw = GL.framebufferValue(), read = GL.readFramebufferValue();
		if (read != draw) GL.bindDrawFramebuffer(read);
		Native.copyFromTarget(level, destinationX, destinationY, x, y, width, height);
		if (read != draw) {
			GL.bindDrawFramebuffer(draw);
			GL.bindReadFramebuffer(read);
		}
	}

	// luka: what a texture holds, for mods that check an allocation (GL_TEXTURE_WIDTH and so on)
	public static int glGetTexLevelParameteri(int target, int level, int name) {
		if (target == 0x8064 && name == 0x1000) { // GL_PROXY_TEXTURE_2D, GL_TEXTURE_WIDTH
			return proxyWidth <= Native.maxTextureSize() ? proxyWidth : 0;
		}
		int texture = TextureNames.current();
		Tex tex = TEXTURES.get(texture);
		switch (name) {
			case 0x1000: // GL_TEXTURE_WIDTH
				if (tex != null && tex.width > 0) return tex.width >> level;
				return TextureNames.has(texture) ? Native.textureWidth(TextureNames.handle(texture)) >> level : 0;
			case 0x1001: // GL_TEXTURE_HEIGHT
				if (tex != null && tex.height > 0) return tex.height >> level;
				return TextureNames.has(texture) ? Native.textureHeight(TextureNames.handle(texture)) >> level : 0;
			case 0x8071: // GL_TEXTURE_DEPTH
				return 1;
			case 0x1003: // GL_TEXTURE_INTERNAL_FORMAT
				return tex != null && tex.floating ? 0x881A : 0x8058; // GL_RGBA16F, GL_RGBA8
			default:
				return 0;
		}
	}

	public static void glGetTexLevelParameteriv(int target, int level, int name, IntBuffer destination) {
		destination.put(destination.position(), glGetTexLevelParameteri(target, level, name));
	}

	public static void glGetTexLevelParameter(int target, int level, int name, IntBuffer destination) {
		glGetTexLevelParameteriv(target, level, name, destination);
	}

	// ---- queries ----

	public static int glGetError() {
		return 0;
	}

	public static String glGetString(int name) {
		return GLCapabilities.string(name);
	}

	public static int glGetInteger(int name) {
		switch (name) {
			case 0x8CA6: // GL_FRAMEBUFFER_BINDING / GL_DRAW_FRAMEBUFFER_BINDING
				return currentFramebufferId();
			case 0x8CAA: // GL_READ_FRAMEBUFFER_BINDING
				return framebufferId(GL.readFramebufferValue());
			// luka: the window is the back buffer, a framebuffer draws into its first colour attachment
			case 0x0C01: // GL_DRAW_BUFFER
				return GL.framebufferValue() == 0L ? 0x0405 : 0x8CE0;
			case 0x0C02: // GL_READ_BUFFER
				return GL.readFramebufferValue() == 0L ? 0x0405 : 0x8CE0;
			case 0x8CA7: // GL_RENDERBUFFER_BINDING
				return boundRenderbuffer;
			case 0x8B8D: // GL_CURRENT_PROGRAM
				return currentProgram;
			case 0x8069: // GL_TEXTURE_BINDING_2D
				return TextureNames.current();
			case 0x0BA0: // GL_MATRIX_MODE
				return GL.matrixModeValue();
			case 0x84E0: // GL_ACTIVE_TEXTURE
				return 0x84C0 + GL.activeUnit();
			case 0x0D33: // GL_MAX_TEXTURE_SIZE
				return 16384;
			// luka: mods read these to put state back afterwards, so answering 0 would restore a broken state
			case 0x80C9: // GL_BLEND_SRC_RGB
			case 0x0BE1: // GL_BLEND_SRC
				return GL.blendValue(0);
			case 0x80C8: // GL_BLEND_DST_RGB
			case 0x0BE0: // GL_BLEND_DST
				return GL.blendValue(1);
			case 0x80CB: // GL_BLEND_SRC_ALPHA
				return GL.blendValue(2);
			case 0x80CA: // GL_BLEND_DST_ALPHA
				return GL.blendValue(3);
			case 0x0BC1: // GL_ALPHA_TEST_FUNC
				return GL.alphaFunctionValue();
			case 0x0B74: // GL_DEPTH_FUNC
				return GL.depthFunctionValue();
			case 0x0B45: // GL_CULL_FACE_MODE
				return GL.cullFaceValue();
			default:
				return 0;
		}
	}

	public static void glGetInteger(int name, IntBuffer destination) {
		if (name == 0x0BA2) { // GL_VIEWPORT
			GLState.readViewport(Memory.address(destination));
		} else {
			destination.put(destination.position(), glGetInteger(name));
		}
	}

	public static void glGetIntegerv(int name, IntBuffer destination) {
		glGetInteger(name, destination);
	}

	public static boolean glGetBoolean(int name) {
		switch (name) {
			case 0x0B72: // GL_DEPTH_WRITEMASK
				return GL.depthMaskValue();
			case 0x0C23: // GL_COLOR_WRITEMASK
				return true;
			default:
				return false;
		}
	}

	public static void glGetBoolean(int name, ByteBuffer destination) {
		byte value = (byte) (glGetBoolean(name) ? 1 : 0);
		int at = destination.position();
		int count = name == 0x0C23 ? 4 : 1;
		for (int i = 0; i < count; i++) destination.put(at + i, value);
	}

	public static float glGetFloat(int name) {
		if (name == 0x0BC2) return GL.alphaReferenceValue(); // GL_ALPHA_TEST_REF
		return name == 0x0B21 ? GL.lineWidthValue() : 0f;
	}

	public static void glGetFloat(int name, FloatBuffer destination) {
		switch (name) {
			case 0x0BA6: // GL_MODELVIEW_MATRIX
			case 0x0BA7: // GL_PROJECTION_MATRIX
			case 0x0BA8: // GL_TEXTURE_MATRIX
				GLState.readMatrix(name, Memory.address(destination));
				break;
			case 0x0B00: { // GL_CURRENT_COLOR
				int at = destination.position();
				for (int i = 0; i < 4; i++) destination.put(at + i, GL.currentColor[i]);
				break;
			}
			default:
				destination.put(destination.position(), glGetFloat(name));
				break;
		}
	}

	public static void glGetFloatv(int name, FloatBuffer destination) {
		glGetFloat(name, destination);
	}

	// ---- textures and framebuffers created by mods ----

	private static final class Tex {
		int width, height;
		/** mip levels the renderer image was created with (1 = no mipmap). */
		int levels = 1;
		boolean floating;
		boolean ownedByFramebuffer;
		final Map<Integer, Float> parameters = new HashMap<>();
	}

	private static final class Fbo {
		long handle;
		int color;
		int colorRenderbuffer; // luka: a renderbuffer as the colour attachment instead of a texture
		boolean depth;
	}

	// luka: renderbuffers are storage sizes; the renderer's framebuffer holds the image
	private record Renderbuffer(int width, int height, int format) {
	}

	private static final Map<Integer, Renderbuffer> RENDERBUFFERS = new HashMap<>();
	private static int boundRenderbuffer;
	/** luka: the framebuffer bound for reading when it is not the one drawn into (GL_READ_FRAMEBUFFER). */
	private static Fbo readFbo;

	private static final Map<Integer, Tex> TEXTURES = new HashMap<>();
	private static final Map<Integer, Fbo> FRAMEBUFFERS = new HashMap<>();
	private static final Map<Long, Integer> FRAMEBUFFER_IDS = new HashMap<>();
	private static int nextFramebuffer = 1;
	private static int nextRenderbuffer = 1;
	private static Fbo boundFbo;
	private static long mainFramebuffer;

	/**
	 * 热路径上的诊断打印开关。{@code glTexImage2D} / {@code glRenderbufferStorage} / {@code glCheckFramebufferStatus}
	 * 每次资源重载都是成百上千次调用，无条件 println 会在游戏线程上同步刷盘，把"从菜单回来要等多久"这类
	 * 时间量歪。要排障时加 {@code -Dastatine.trace=true}。
	 */
	private static final boolean TRACE = Boolean.getBoolean("astatine.trace");

	/**
	 * native 渲染器重建之后（{@code Renderer::initialize} 第二次被调用，OptiFine 的抗锯齿会 Display.destroy()+create()）
	 * 它手里的所有 Texture / GpuImage 都已经析构，而这里的 name → Texture* 映射还是旧的句柄 ——
	 * 下一次 textureAllocate 就是 reinterpret_cast 一个悬垂指针，上传会落进已释放的内存，
	 * 表现是某几张贴图采样到垃圾、其余正常（草方块最容易看出来），且结果取决于堆复用顺序。
	 * 所以 native shutdown 之后必须把这几张表清空。
	 */
	public static void resetRendererHandles() {
		TextureNames.clear();
		TEXTURES.clear();
		FRAMEBUFFERS.clear();
		FRAMEBUFFER_IDS.clear();
		RENDERBUFFERS.clear();
		boundFbo = null;
		readFbo = null;
		boundRenderbuffer = 0;
		mainFramebuffer = 0L;
		nextFramebuffer = 1;
		nextRenderbuffer = 1;
		// luka: Native.initialize() 重建了整个 Renderer，GeometryArena 里每个 ListDraw.mesh 都成了野指针。
		// 留着比清掉更糟：glCallList 照样查得到记录、照样 drawMesh(死句柄)，静默什么都不画；而 ModelRenderer
		// 的 compiled 还是 true，不会重新编译 —— 表现就是"物体凭空消失"（箱子这类长期存活的模型最典型）。
		LISTS.clear();
		COMPILING.clear();
		nextList = 1;              // 新旧 id 空间不能重叠，否则会拿到"看起来有效但属于别的 list"的记录
		modelRebuildPending = true;
	}

	/**
	 * 渲染器重建后，长期存活的模型（箱子/告示牌这类 TileEntitySpecialRenderer 的字段）还挂着 compiled=true 和
	 * 已经失效的 list id，只能由上层触发一次重编译。游戏线程每帧读一次这个标志，零成本。
	 */
	private static boolean modelRebuildPending;

	public static boolean consumeModelRebuild() {
		if (!modelRebuildPending) return false;
		modelRebuildPending = false;
		return true;
	}

	/** Gives a renderer framebuffer an OpenGL-style id so mods can save and restore it. */
	public static int registerFramebuffer(long handle) {		Integer known = FRAMEBUFFER_IDS.get(handle);
		if (known != null) return known;
		if (mainFramebuffer == 0L) mainFramebuffer = handle; // the game creates its main render target first
		int id = nextFramebuffer++;
		Fbo fbo = new Fbo();
		fbo.handle = handle;
		FRAMEBUFFERS.put(id, fbo);
		FRAMEBUFFER_IDS.put(handle, id);
		return id;
	}

	/** The renderer framebuffer behind an OpenGL-style id, or 0 when it has none (yet). */
	public static long framebufferHandle(int id) {
		Fbo fbo = FRAMEBUFFERS.get(id);
		return fbo == null ? 0L : fbo.handle;
	}

	private static int currentFramebufferId() {
		return framebufferId(GL.framebufferValue());
	}

	private static int framebufferId(long handle) {
		return handle == 0L ? 0 : registerFramebuffer(handle);
	}

	public static int glGenTextures() {
		int name = TextureNames.allocate();
		TextureNames.put(name, Native.textureCreate());
		GL.textureChanged(); // luka: 新纹理可能落在刚释放的地址上，和影子里的旧句柄值相同
		return name;
	}

	public static void glDeleteTextures(int name) {
		Tex tex = TEXTURES.remove(name);
		if (tex == null || !tex.ownedByFramebuffer) {
			if (TextureNames.has(name)) Native.textureDetach(TextureNames.handle(name));
		}
		TextureNames.remove(name);
		GL.textureChanged(); // luka: 句柄可能在同一个地址被重新分配，绑定影子必须失效
	}

	/**
	 * How many mip levels the renderer should create an image with. OpenGL derives that from
	 * {@code GL_TEXTURE_MAX_LEVEL} (a texture without one has the whole chain), clamped to the chain the base
	 * dimensions allow. Vanilla sets it right before it allocates the atlas ({@code GL_TEXTURE_MAX_LEVEL = 4}), so the
	 * block atlas gets five levels instead of an unusable pyramid of undefined levels.
	 */
	private static int mipLevels(Tex tex, int width, int height) {
		int chain = 1 + floorLog2(Math.max(width, height));
		Float maxLevel = tex.parameters.get(0x813D); // GL_TEXTURE_MAX_LEVEL
		if (maxLevel == null) return chain;
		int levels = Math.max(0, (int) (float) maxLevel) + 1;
		return Math.min(levels, chain);
	}

	private static int floorLog2(int value) {
		return value <= 0 ? 0 : 31 - Integer.numberOfLeadingZeros(value);
	}

	/**
	 * {@code level > 0} is a mip level: it only ever carries pixels for storage that level 0 already created, so it
	 * never re-sizes the image. The old {@code if (level != 0) return} dropped those calls outright, and it also reset
	 * {@code width}/{@code height} from a smaller mip.
	 */
	public static void glTexImage2D(int target, int level, int internalFormat, int width, int height, int border, int format, int type, ByteBuffer pixels) {
		if (target == 0x8064) { // GL_PROXY_TEXTURE_2D: Minecraft.getMaxTextureSize probes this
			if (level == 0) proxyWidth = width;
			return;
		}
		if (level < 0) return;
		int name = TextureNames.current();
		Tex tex = TEXTURES.computeIfAbsent(name, key -> new Tex());
		if (level == 0) {
			// only level 0 describes the image: a higher level is a smaller view of the same texture
			tex.width = width;
			tex.height = height;
			tex.floating = internalFormat == 0x881A; // GL_RGBA16F: storage comes with its framebuffer
			tex.levels = mipLevels(tex, width, height);
		} else if (tex.width <= 0 || !TextureNames.has(name)) {
			return; // a mip level without storage: nothing to write into
		}
		if (tex.floating) return;
		// 热路径诊断（-Dastatine.trace=true）：否则每次资源重载上千行 println 会在游戏线程上同步刷盘，
		// 把"从菜单回来鼠标要等多久"这类时间量歪。
		if (TRACE) {
			System.out.println("[trace] texImage2D name=" + name + " level=" + level + " " + width + "x" + height
				+ " internal=0x" + Integer.toHexString(internalFormat) + " levels=" + tex.levels
				+ " pixels=" + (pixels == null ? "null" : "yes"));
		}
		if (level == 0) {
			if (!TextureNames.has(name)) create(name, tex);
			Native.textureAllocate(TextureNames.handle(name), width, height, tex.levels);
		}
		if (pixels == null) return; // "allocate only" is how vanilla sets up the atlas before it uploads each sprite
		long handle = TextureNames.handle(name);
		ByteBuffer bgra = ByteBuffer.allocateDirect(width * height * 4).order(ByteOrder.nativeOrder());
		for (int i = 0, at = pixels.position(), n = width * height; i < n; i++, at += 4) {
			byte a = pixels.get(at), b = pixels.get(at + 1), c = pixels.get(at + 2), d = pixels.get(at + 3);
			if (format == 0x1908) bgra.put(c).put(b).put(a).put(d); // GL_RGBA
			else bgra.put(a).put(b).put(c).put(d);
		}
		Native.textureUpload(handle, level, 0, 0, width, height, Memory.address(bgra));
	}

	/**
	 * Vanilla binds a name and sets its parameters before the first glTexImage2D, which is where the renderer's texture
	 * is made, so they are applied again here. Without the mipmap limit the block atlas is sampled past the levels
	 * vanilla fills in and distant ground comes out empty.
	 */
	private static void create(int name, Tex tex) {
		TextureNames.put(name, Native.textureCreate());
		GL.bindTexture(TextureNames.handle(name));
		for (Map.Entry<Integer, Float> parameter : tex.parameters.entrySet()) GL.textureParameter(parameter.getKey(), parameter.getValue());
	}

	public static int glGenFramebuffers() {
		int id = nextFramebuffer++;
		FRAMEBUFFERS.put(id, new Fbo());
		return id;
	}

	public static void glDeleteFramebuffers(int id) {
		Fbo fbo = FRAMEBUFFERS.remove(id);
		if (fbo == null) return;
		if (fbo == boundFbo) glBindFramebuffer(0x8D40, 0);
		if (fbo == readFbo) {
			readFbo = null;
			GL.bindReadFramebuffer(GL.framebufferValue());
		}
		if (fbo.handle != 0L) {
			FRAMEBUFFER_IDS.remove(fbo.handle);
			if (fbo.handle == mainFramebuffer) mainFramebuffer = 0L;
			Native.framebufferRelease(fbo.handle);
		}
		if (fbo.color != 0 && TEXTURES.containsKey(fbo.color)) TextureNames.remove(fbo.color);
	}

	/** Attachments are collected first and the renderer object is built once the framebuffer is complete. */
	private static void materialize(Fbo fbo) {
		if (fbo == null || fbo.handle != 0L) return;
		if (fbo.color == 0 && fbo.colorRenderbuffer != 0) {
			Renderbuffer storage = RENDERBUFFERS.get(fbo.colorRenderbuffer);
			if (storage == null || storage.width() <= 0) return;
			boolean floating = storage.format() == 0x881A; // GL_RGBA16F
			fbo.handle = floating ? Native.framebufferCreateFloat(storage.width(), storage.height())
					: Native.framebufferCreate(storage.width(), storage.height(), fbo.depth);
			FRAMEBUFFER_IDS.put(fbo.handle, idOf(fbo));
			return;
		}
		if (fbo.color == 0) return;
		Tex tex = TEXTURES.get(fbo.color);
		if (tex == null || tex.width <= 0) return;
		fbo.handle = tex.floating ? Native.framebufferCreateFloat(tex.width, tex.height) : Native.framebufferCreate(tex.width, tex.height, fbo.depth);
		if (mainFramebuffer == 0L) mainFramebuffer = fbo.handle;
		tex.ownedByFramebuffer = true;
		long colorTexture = Native.framebufferTexture(fbo.handle);
		TextureNames.put(fbo.color, colorTexture);
		// the filter and wrap settings were made on the placeholder: without them the default mipmapped filter makes this texture incomplete
		GL.bindTexture(colorTexture);
		GL.textureParameter(0x2801, 0x2601); // GL_TEXTURE_MIN_FILTER = GL_LINEAR unless the mod chose otherwise below
		for (Map.Entry<Integer, Float> parameter : tex.parameters.entrySet()) GL.textureParameter(parameter.getKey(), parameter.getValue());
		GL.bindTexture(TextureNames.handle(TextureNames.current()));
		FRAMEBUFFER_IDS.put(fbo.handle, idOf(fbo));
	}

	private static int idOf(Fbo fbo) {
		for (Map.Entry<Integer, Fbo> entry : FRAMEBUFFERS.entrySet()) {
			if (entry.getValue() == fbo) return entry.getKey();
		}
		return 0;
	}

	private static final int READ_FRAMEBUFFER = 0x8CA8, DRAW_FRAMEBUFFER = 0x8CA9;

	public static void glBindFramebuffer(int target, int id) {
		materialize(boundFbo);
		materialize(readFbo);
		Fbo fbo = id == 0 ? null : FRAMEBUFFERS.get(id);
		if (id != 0 && fbo == null) return;
		materialize(fbo);
		long handle = fbo == null ? 0L : fbo.handle;
		// luka: GL_READ_FRAMEBUFFER moves only the read binding, GL_DRAW_FRAMEBUFFER only the draw binding
		if (target == READ_FRAMEBUFFER) {
			readFbo = fbo;
			GL.bindReadFramebuffer(handle);
			return;
		}
		boundFbo = fbo;
		if (target != DRAW_FRAMEBUFFER) readFbo = fbo;
		if (fbo != null && handle == 0L) return; // attachments still to come: bound once they are complete
		long read = GL.readFramebufferValue();
		GL.bindFramebuffer(handle);
		if (target == DRAW_FRAMEBUFFER) GL.bindReadFramebuffer(read);
	}

	/** luka: the framebuffer a target names now, or null for the window. */
	private static Fbo framebufferFor(int target) {
		if (target == READ_FRAMEBUFFER) {
			if (readFbo != null && (readFbo.handle == 0L || readFbo.handle == GL.readFramebufferValue())) return readFbo;
			long handle = GL.readFramebufferValue();
			return handle == 0L ? null : FRAMEBUFFERS.get(registerFramebuffer(handle));
		}
		if (boundFbo != null && (boundFbo.handle == 0L || boundFbo.handle == GL.framebufferValue())) return boundFbo;
		long handle = GL.framebufferValue();
		return handle == 0L ? null : FRAMEBUFFERS.get(registerFramebuffer(handle));
	}

	public static void glFramebufferTexture2D(int target, int attachment, int textureTarget, int texture, int level) {
		Fbo fbo = target == READ_FRAMEBUFFER ? readFbo : boundFbo;
		if (fbo != null && attachment == 0x8CE0) { // GL_COLOR_ATTACHMENT0
			fbo.color = texture;
			fbo.colorRenderbuffer = 0;
		}
	}

	public static void glFramebufferRenderbuffer(int target, int attachment, int renderbufferTarget, int renderbuffer) {
		Fbo fbo = target == READ_FRAMEBUFFER ? readFbo : boundFbo;
		if (fbo == null) return;
		if (attachment == 0x8D00 || attachment == 0x821A) fbo.depth = true; // depth or depth-stencil
		if (attachment == 0x8CE0) { // luka: a colour renderbuffer
			fbo.colorRenderbuffer = renderbuffer;
			fbo.color = 0;
		}
	}

	public static int glGenRenderbuffers() {
		return nextRenderbuffer++;
	}

	public static void glBindRenderbuffer(int target, int renderbuffer) {
		boundRenderbuffer = renderbuffer;
	}

	public static void glRenderbufferStorage(int target, int format, int width, int height) {
		if (TRACE) {
			System.out.println("[trace] renderbufferStorage " + width + "x" + height + " format=0x" + Integer.toHexString(format));
		}
		if (boundRenderbuffer != 0) RENDERBUFFERS.put(boundRenderbuffer, new Renderbuffer(width, height, format));
	}

	public static void glDeleteRenderbuffers(int renderbuffer) {
		RENDERBUFFERS.remove(renderbuffer);
		if (boundRenderbuffer == renderbuffer) boundRenderbuffer = 0;
	}

	public static int glCheckFramebufferStatus(int target) {
		if (TRACE) {
			System.out.println("[trace] checkFramebufferStatus (this triggers the renderer framebuffer)");
		}
		Fbo fbo = target == READ_FRAMEBUFFER ? readFbo : boundFbo;
		if (fbo != null) {
			materialize(fbo);
			if (fbo.handle != 0L) {
				if (target == READ_FRAMEBUFFER) {
					GL.bindReadFramebuffer(fbo.handle);
				} else if (fbo.handle != GL.framebufferValue()) {
					long read = GL.readFramebufferValue();
					GL.bindFramebuffer(fbo.handle);
					if (target == DRAW_FRAMEBUFFER || readFbo != fbo) GL.bindReadFramebuffer(read);
				}
			}
		}
		return 0x8CD5; // GL_FRAMEBUFFER_COMPLETE
	}

	// luka: what a framebuffer's colour attachment is, for mods that check the target before drawing into it
	public static int glGetFramebufferAttachmentParameteri(int target, int attachment, int name) {
		Fbo fbo = framebufferFor(target);
		if (fbo == null || attachment != 0x8CE0) return 0;
		if (fbo.color == 0 && fbo.colorRenderbuffer == 0 && fbo.handle != 0L) adoptColorTexture(fbo);
		switch (name) {
			case 0x8CD0: // GL_FRAMEBUFFER_ATTACHMENT_OBJECT_TYPE
				return fbo.color != 0 ? 0x1702 : fbo.colorRenderbuffer != 0 ? 0x8D41 : 0; // GL_TEXTURE, GL_RENDERBUFFER
			case 0x8CD1: // GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME
				return fbo.color != 0 ? fbo.color : fbo.colorRenderbuffer;
			default: // the mip level, cube face and layer are all zero
				return 0;
		}
	}

	public static void glGetFramebufferAttachmentParameteriv(int target, int attachment, int name, IntBuffer destination) {
		destination.put(destination.position(), glGetFramebufferAttachmentParameteri(target, attachment, name));
	}

	public static void glGetFramebufferAttachmentParameter(int target, int attachment, int name, IntBuffer destination) {
		glGetFramebufferAttachmentParameteriv(target, attachment, name, destination);
	}

	/** A framebuffer the renderer made itself (the game's main target) gets a texture name for its colour image. */
	private static void adoptColorTexture(Fbo fbo) {
		long texture = Native.framebufferTexture(fbo.handle);
		if (texture == 0L) return;
		int name = TextureNames.allocate();
		TextureNames.put(name, texture);
		Tex tex = new Tex();
		tex.width = Native.textureWidth(texture);
		tex.height = Native.textureHeight(texture);
		tex.ownedByFramebuffer = true;
		TEXTURES.put(name, tex);
		fbo.color = name;
	}

	// luka: glBlitFramebuffer, colour only, from the read framebuffer to the draw framebuffer
	public static void glBlitFramebuffer(int sourceX0, int sourceY0, int sourceX1, int sourceY1, int destinationX0,
			int destinationY0, int destinationX1, int destinationY1, int mask, int filter) {
		if ((mask & 0x4000) == 0 || !blitAvailable) return; // GL_COLOR_BUFFER_BIT
		try {
			Native.framebufferCopy(GL.readFramebufferValue(), GL.framebufferValue(), sourceX0, sourceY0, sourceX1,
					sourceY1, destinationX0, destinationY0, destinationX1, destinationY1, filter == 0x2601); // GL_LINEAR
		} catch (UnsatisfiedLinkError olderLibrary) {
			blitAvailable = false; // a native library built before blits: they do nothing, as they used to
		}
	}

	private static boolean blitAvailable = true;

	// ---- luka: GPU timer queries, answered with the time the call was made on the game thread ----

	private static final Map<Integer, long[]> QUERIES = new HashMap<>();
	private static int nextQuery = 1;
	private static int activeQuery;

	public static int glGenQueries() {
		int id = nextQuery++;
		QUERIES.put(id, new long[2]);
		return id;
	}

	public static void glDeleteQueries(int query) {
		QUERIES.remove(query);
	}

	public static void glQueryCounter(int query, int target) {
		long[] value = QUERIES.get(query);
		if (value != null) value[0] = System.nanoTime();
	}

	public static void glBeginQuery(int target, int query) {
		long[] value = QUERIES.get(query);
		if (value != null) value[1] = System.nanoTime();
		activeQuery = query;
	}

	public static void glEndQuery(int target) {
		long[] value = QUERIES.get(activeQuery);
		if (value != null) value[0] = System.nanoTime() - value[1];
		activeQuery = 0;
	}

	public static long glGetQueryObjectui64(int query, int name) {
		if (name == 0x8867) return 1; // GL_QUERY_RESULT_AVAILABLE
		long[] value = QUERIES.get(query);
		return value == null ? 0L : value[0];
	}

	public static long glGetQueryObjecti64(int query, int name) {
		return glGetQueryObjectui64(query, name);
	}

	public static int glGetQueryObjecti(int query, int name) {
		return (int) glGetQueryObjectui64(query, name);
	}

	public static int glGetQueryObjectui(int query, int name) {
		return glGetQueryObjecti(query, name);
	}

	public static void glGetQueryObjectiv(int query, int name, IntBuffer destination) {
		destination.put(destination.position(), glGetQueryObjecti(query, name));
	}

	public static void glGetQueryObjectuiv(int query, int name, IntBuffer destination) {
		glGetQueryObjectiv(query, name, destination);
	}

	public static void glGetQueryObject(int query, int name, IntBuffer destination) {
		glGetQueryObjectiv(query, name, destination);
	}

	// ---- pixel read-back (screen capture): pixel buffers are plain memory, reads complete immediately ----

	private static final Map<Integer, ByteBuffer> PIXEL_BUFFERS = new HashMap<>();
	private static int nextPixelBuffer = 1;
	private static int boundPackBuffer;
	private static int packAlignment = 4;

	public static int glGenBuffers() {
		return nextPixelBuffer++;
	}

	public static void glBindBuffer(int target, int buffer) {
		if (target == 0x88EB) boundPackBuffer = buffer; // GL_PIXEL_PACK_BUFFER
	}

	public static void glBufferData(int target, long size, int usage) {
		if (target == 0x88EB && boundPackBuffer != 0) {
			PIXEL_BUFFERS.put(boundPackBuffer, ByteBuffer.allocateDirect((int) size).order(ByteOrder.nativeOrder()));
		}
	}

	public static ByteBuffer glMapBuffer(int target, int access, long length, ByteBuffer old) {
		ByteBuffer buffer = target == 0x88EB ? PIXEL_BUFFERS.get(boundPackBuffer) : null;
		if (buffer != null) {
			buffer.clear();
			PendingRead read = PENDING_READS.remove(boundPackBuffer);
			if (read != null) Native.readbackFinish(read.ticket, read.format, read.alignment, Memory.address(buffer) + read.offset);
		}
		return buffer;
	}

	public static ByteBuffer glMapBuffer(int target, int access) {
		return glMapBuffer(target, access, 0L, null);
	}

	public static boolean glUnmapBuffer(int target) {
		return true;
	}

	public static void glDeleteBuffers(int buffer) {
		PIXEL_BUFFERS.remove(buffer);
		PENDING_READS.remove(buffer);
	}

	public static void glPixelStorei(int name, int value) {
		if (name == 0x0D05) packAlignment = Math.max(1, value); // GL_PACK_ALIGNMENT
	}

	public static void glReadPixels(int x, int y, int width, int height, int format, int type, long offset) {
		ByteBuffer buffer = PIXEL_BUFFERS.get(boundPackBuffer);
		if (buffer == null || offset + readBytes(width, height, format) > buffer.capacity()) return;
		long ticket = beginRead(x, y, width, height);
		if (ticket != 0L) PENDING_READS.put(boundPackBuffer, new PendingRead(ticket, format, packAlignment, offset));
	}

	public static void glReadPixels(int x, int y, int width, int height, int format, int type, ByteBuffer pixels) {
		if (readBytes(width, height, format) > pixels.remaining()) return;
		long ticket = beginRead(x, y, width, height);
		if (ticket != 0L) Native.readbackFinish(ticket, format, packAlignment, Memory.address(pixels) + pixels.position());
	}

	private static long beginRead(int x, int y, int width, int height) {
		long framebuffer = GL.framebufferValue();
		if (framebuffer == 0L) framebuffer = mainFramebuffer;
		if (framebuffer == 0L) return 0L;
		return Native.readbackBegin(Native.framebufferTexture(framebuffer), x, y, width, height);
	}

	private static long readBytes(int width, int height, int format) {
		int components = format == 0x1907 || format == 0x80E0 ? 3 : format == 0x1908 || format == 0x80E1 ? 4 : 1;
		long rowBytes = (long) width * components;
		return height * (rowBytes + (packAlignment - rowBytes % packAlignment) % packAlignment);
	}

	private record PendingRead(long ticket, int format, int alignment, long offset) {
	}

	private static final Map<Integer, PendingRead> PENDING_READS = new HashMap<>();

	// ---- GLSL programs: luka's own run as built-in Vulkan shaders, chosen from their source; any other is translated
	// to Vulkan GLSL and compiled at run time (CustomProgram) ----

	private static final int LOCATION_FIRST = 0, LOCATION_SAMPLER = 2;
	private static final org.apache.logging.log4j.Logger PROGRAM_LOG = org.apache.logging.log4j.LogManager.getLogger("Astatine/GLSL");
	/** -Dluka.glslPrograms=false or ASTATINE_GLSL_PROGRAMS=0 keeps other programs failing to link, as before. */
	private static final boolean TRANSLATE = !"false".equals(System.getProperty("luka.glslPrograms"))
			&& !"0".equals(System.getenv("ASTATINE_GLSL_PROGRAMS"));
	private static final Map<Integer, String> SHADER_SOURCES = new HashMap<>();
	private static final Map<Integer, Integer> SHADER_TYPES = new HashMap<>();
	private static final Map<Integer, List<Integer>> PROGRAM_SHADERS = new HashMap<>();
	private static final Map<Integer, Integer> PROGRAM_KINDS = new HashMap<>();
	private static final Map<Integer, CustomProgram> CUSTOM_PROGRAMS = new HashMap<>();
	private static final Map<Integer, String> PROGRAM_LOGS = new HashMap<>();
	private static int nextShader = 1;
	private static int currentProgram;
	private static CustomProgram currentCustom;
	private static boolean customBound;

	public static int glCreateShader(int type) {
		int id = nextShader++;
		SHADER_TYPES.put(id, type);
		return id;
	}

	public static void glShaderSource(int shader, CharSequence source) {
		SHADER_SOURCES.put(shader, source.toString());
	}

	public static void glShaderSource(int shader, CharSequence... sources) {
		SHADER_SOURCES.put(shader, String.join("\n", sources));
	}

	public static void glShaderSource(int shader, ByteBuffer source) {
		byte[] bytes = new byte[source.remaining()];
		source.duplicate().get(bytes);
		SHADER_SOURCES.put(shader, new String(bytes, java.nio.charset.StandardCharsets.UTF_8));
	}

	public static void glDeleteShader(int shader) {
		SHADER_SOURCES.remove(shader);
		SHADER_TYPES.remove(shader);
	}

	public static int glGetShaderi(int shader, int name) {
		// GL_INFO_LOG_LENGTH: an empty log; GL_COMPILE_STATUS: success, the program is compiled when it is linked
		return name == 0x8B84 ? 0 : 1;
	}

	public static String glGetShaderInfoLog(int shader, int maxLength) {
		return "";
	}

	public static int glCreateProgram() {
		int id = nextShader++;
		PROGRAM_SHADERS.put(id, new ArrayList<>());
		return id;
	}

	public static void glAttachShader(int program, int shader) {
		List<Integer> shaders = PROGRAM_SHADERS.get(program);
		if (shaders != null) shaders.add(shader);
	}

	public static void glDetachShader(int program, int shader) {
		List<Integer> shaders = PROGRAM_SHADERS.get(program);
		if (shaders != null) shaders.remove(Integer.valueOf(shader));
	}

	public static void glLinkProgram(int program) {
		int kind = 0;
		List<Integer> shaders = PROGRAM_SHADERS.get(program);
		List<String> vertex = new ArrayList<>(), fragment = new ArrayList<>();
		if (shaders != null) {
			for (int shader : shaders) {
				String source = SHADER_SOURCES.get(shader);
				if (source == null) continue;
				if (source.contains("lumaRange")) kind = 1;
				else if (source.contains("vec3(2.2)) * weight")) kind = 2;
				else if (source.contains("vec3(1.0 / 2.2)")) kind = 3;
				Integer type = SHADER_TYPES.get(shader);
				if (type != null && type == 0x8B31) vertex.add(source); // GL_VERTEX_SHADER
				else if (type != null && type == 0x8B30) fragment.add(source); // GL_FRAGMENT_SHADER
			}
		}
		PROGRAM_KINDS.put(program, kind);
		CUSTOM_PROGRAMS.remove(program);
		PROGRAM_LOGS.remove(program);
		if (kind != 0) return;
		if (!TRANSLATE) {
			PROGRAM_LOGS.put(program, "program is not one of the shaders this renderer provides");
		} else if (vertex.isEmpty() || fragment.isEmpty()) {
			PROGRAM_LOGS.put(program, "a program needs a vertex and a fragment shader on this renderer");
		} else {
			try {
				CustomProgram linked = CustomProgram.link(vertex, fragment);
				CUSTOM_PROGRAMS.put(program, linked);
				PROGRAM_LOG.info("GLSL program {} runs as Vulkan program {} (uniforms {})", program, linked.id, linked.uniformNames());
			} catch (CustomProgram.LinkException failure) {
				PROGRAM_LOGS.put(program, failure.getMessage());
				PROGRAM_LOG.warn("GLSL program {} did not link: {}", program, failure.getMessage());
			}
		}
		if (program == currentProgram) glUseProgram(program);
	}

	public static int glGetProgrami(int program, int name) {
		if (name == 0x8B82) { // GL_LINK_STATUS
			Integer kind = PROGRAM_KINDS.get(program);
			return kind != null && kind != 0 || CUSTOM_PROGRAMS.containsKey(program) ? 1 : 0;
		}
		if (name == 0x8B84) { // GL_INFO_LOG_LENGTH
			String log = PROGRAM_LOGS.get(program);
			return log == null ? 0 : log.length() + 1;
		}
		return 1;
	}

	public static void glGetProgramiv(int program, int name, IntBuffer destination) {
		destination.put(destination.position(), glGetProgrami(program, name));
	}

	public static String glGetProgramInfoLog(int program, int maxLength) {
		String log = PROGRAM_LOGS.getOrDefault(program, "");
		return log.length() > maxLength ? log.substring(0, Math.max(0, maxLength)) : log;
	}

	public static String glGetProgramInfoLog(int program) {
		return PROGRAM_LOGS.getOrDefault(program, "");
	}

	public static void glDeleteProgram(int program) {
		PROGRAM_SHADERS.remove(program);
		PROGRAM_KINDS.remove(program);
		CUSTOM_PROGRAMS.remove(program);
		PROGRAM_LOGS.remove(program);
	}

	public static void glUseProgram(int program) {
		currentProgram = program;
		CustomProgram custom = CUSTOM_PROGRAMS.get(program);
		currentCustom = custom;
		if (custom != null) {
			GL.program(0);
			GL.customProgram(custom.id);
			GL.programData(custom.words, custom.words.length);
			customBound = true;
			return;
		}
		if (customBound) {
			GL.customProgram(0);
			customBound = false;
		}
		Integer kind = PROGRAM_KINDS.get(program);
		GL.program(kind == null ? 0 : kind);
	}

	public static int glGetUniformLocation(int program, CharSequence name) {
		String text = name.toString();
		CustomProgram custom = CUSTOM_PROGRAMS.get(program);
		if (custom != null) return custom.location(text);
		if (text.equals("weight") || text.equals("resolution")) return LOCATION_FIRST;
		return LOCATION_SAMPLER;
	}

	public static int glGetUniformLocation(int program, ByteBuffer name) {
		byte[] bytes = new byte[name.remaining()];
		name.duplicate().get(bytes);
		int length = 0;
		while (length < bytes.length && bytes[length] != 0) length++;
		return glGetUniformLocation(program, new String(bytes, 0, length, java.nio.charset.StandardCharsets.UTF_8));
	}

	/** Sends the current custom program's uniforms after a change. */
	private static void uniformsChanged() {
		GL.programData(currentCustom.words, currentCustom.words.length);
	}

	public static void glUniform1f(int location, float value) {
		if (currentCustom != null) {
			currentCustom.setFloats(location, 1, value);
			uniformsChanged();
		} else if (location == LOCATION_FIRST) {
			GL.programParameters(value, 0f, 0f);
		}
	}

	public static void glUniform2f(int location, float x, float y) {
		if (currentCustom != null) {
			currentCustom.setFloats(location, 2, x, y);
			uniformsChanged();
		} else if (location == LOCATION_FIRST) {
			GL.programParameters(x, y, 0f);
		}
	}

	public static void glUniform3f(int location, float x, float y, float z) {
		if (currentCustom == null) return;
		currentCustom.setFloats(location, 3, x, y, z);
		uniformsChanged();
	}

	public static void glUniform4f(int location, float x, float y, float z, float w) {
		if (currentCustom == null) return;
		currentCustom.setFloats(location, 4, x, y, z, w);
		uniformsChanged();
	}

	public static void glUniform1i(int location, int value) {
		setInts(location, 1, value);
	}

	public static void glUniform2i(int location, int x, int y) {
		setInts(location, 2, x, y);
	}

	public static void glUniform3i(int location, int x, int y, int z) {
		setInts(location, 3, x, y, z);
	}

	public static void glUniform4i(int location, int x, int y, int z, int w) {
		setInts(location, 4, x, y, z, w);
	}

	private static void setInts(int location, int components, int... values) {
		if (currentCustom == null) return;
		currentCustom.setInts(location, components, values, 0, 1);
		uniformsChanged();
	}

	private static void setFloatBuffer(int location, int components, FloatBuffer values) {
		if (currentCustom == null) return;
		float[] copy = new float[values.remaining()];
		values.duplicate().get(copy);
		currentCustom.setFloats(location, components, copy, 0, copy.length / components);
		uniformsChanged();
	}

	private static void setIntBuffer(int location, int components, IntBuffer values) {
		if (currentCustom == null) return;
		int[] copy = new int[values.remaining()];
		values.duplicate().get(copy);
		currentCustom.setInts(location, components, copy, 0, copy.length / components);
		uniformsChanged();
	}

	private static void setMatrixBuffer(int location, int size, boolean transpose, FloatBuffer values) {
		if (currentCustom == null) return;
		float[] copy = new float[values.remaining()];
		values.duplicate().get(copy);
		currentCustom.setMatrices(location, size, transpose, copy, copy.length / (size * size));
		uniformsChanged();
	}

	public static void glUniform1(int location, FloatBuffer values) { setFloatBuffer(location, 1, values); }

	public static void glUniform2(int location, FloatBuffer values) { setFloatBuffer(location, 2, values); }

	public static void glUniform3(int location, FloatBuffer values) { setFloatBuffer(location, 3, values); }

	public static void glUniform4(int location, FloatBuffer values) { setFloatBuffer(location, 4, values); }

	public static void glUniform1fv(int location, FloatBuffer values) { setFloatBuffer(location, 1, values); }

	public static void glUniform2fv(int location, FloatBuffer values) { setFloatBuffer(location, 2, values); }

	public static void glUniform3fv(int location, FloatBuffer values) { setFloatBuffer(location, 3, values); }

	public static void glUniform4fv(int location, FloatBuffer values) { setFloatBuffer(location, 4, values); }

	public static void glUniform1(int location, IntBuffer values) { setIntBuffer(location, 1, values); }

	public static void glUniform2i(int location, IntBuffer values) { setIntBuffer(location, 2, values); }

	public static void glUniform3(int location, IntBuffer values) { setIntBuffer(location, 3, values); }

	public static void glUniform4(int location, IntBuffer values) { setIntBuffer(location, 4, values); }

	public static void glUniform1iv(int location, IntBuffer values) { setIntBuffer(location, 1, values); }

	public static void glUniform2iv(int location, IntBuffer values) { setIntBuffer(location, 2, values); }

	public static void glUniform3iv(int location, IntBuffer values) { setIntBuffer(location, 3, values); }

	public static void glUniform4iv(int location, IntBuffer values) { setIntBuffer(location, 4, values); }

	public static void glUniformMatrix2(int location, boolean transpose, FloatBuffer values) { setMatrixBuffer(location, 2, transpose, values); }

	public static void glUniformMatrix3(int location, boolean transpose, FloatBuffer values) { setMatrixBuffer(location, 3, transpose, values); }

	public static void glUniformMatrix4(int location, boolean transpose, FloatBuffer values) { setMatrixBuffer(location, 4, transpose, values); }

	public static void glUniformMatrix2fv(int location, boolean transpose, FloatBuffer values) { setMatrixBuffer(location, 2, transpose, values); }

	public static void glUniformMatrix3fv(int location, boolean transpose, FloatBuffer values) { setMatrixBuffer(location, 3, transpose, values); }

	public static void glUniformMatrix4fv(int location, boolean transpose, FloatBuffer values) { setMatrixBuffer(location, 4, transpose, values); }

	// ---- immediate mode ----

	private static boolean inBegin;
	private static int beginMode;
	private static int vertices;
	private static float currentS;
	private static float currentT;
	private static ByteBuffer immediate = ByteBuffer.allocateDirect(1 << 16).order(ByteOrder.nativeOrder());
	private static int layout = -1;
	/**
	 * 这一批顶点里有没有真实颜色（Tessellator.hasColor）。立即模式恒为 true。
	 *
	 * <p>native 用它决定画色用白还是吃实时 glColor：顶点带真实颜色时用白乘（否则会被残留的 glColor 染掉，
	 * 那就是当初 chat 文字变黑的原因），不带颜色时只能吃 glColor（盔甲是灰白贴图，颜色全靠它）。
	 * 以前这个判据是从"顶点格式里有没有 COLOR"反推的，那要求这里按绘制内容注册两种格式 —— 格式一变，
	 * pipeline 和 record 的缓存就按格式分裂，同一帧里格式反复切换，命中率掉光、帧率砍半。现在格式恒为
	 * POSITION_TEX_COLOR_NORMAL，判据走这个显式标志。
	 */
	private static boolean colourInVertices = true;
	/** {@link #vertex} 在"这批顶点没有自己的颜色"时写进去的颜色：白。这样 shader 里 inColor × draw.color
	 *  就等于 draw.color（实时 glColor），不会出现"顶点里烘了棕、又乘一遍棕"的双乘。 */
	private static final float[] WHITE = {1f, 1f, 1f, 1f};

	private static int layout() {
		if (layout < 0) {
			ByteBuffer scratch = ByteBuffer.allocateDirect(4 * 20).order(ByteOrder.nativeOrder());
			// usage, type, count, index, offset: position, uv, colour, normal (same layout as vanilla POSITION_TEX_COLOR_NORMAL)
			scratch.putInt(0).putInt(0).putInt(3).putInt(0).putInt(0);
			scratch.putInt(2).putInt(0).putInt(2).putInt(0).putInt(12);
			scratch.putInt(1).putInt(1).putInt(4).putInt(0).putInt(20);
			scratch.putInt(3).putInt(2).putInt(3).putInt(0).putInt(24);
			layout = Native.registerLayout(Memory.address(scratch), 4, STRIDE);
		}
		return layout;
	}

	public static void glBegin(int mode) {
		inBegin = true;
		beginMode = mode;
		vertices = 0;
		immediate.clear();
	}

	public static void glEnd() {
		inBegin = false;
		if (TRACE) traceMapSizes();
		boolean colour = colourInVertices;
		colourInVertices = true;
		if (vertices == 0) {
			return;
		}
		long source = Memory.address(immediate);
		if (!captureDraw(layout(), beginMode, source, vertices, colour)) {
			// luka: inside a shader pack's world pass the draw binds the pack's program
			if (Shaderpacks.isWorldActive()) {
				WorldDraws.draw(layout(), beginMode, source, vertices, colour);
			} else {
				Native.draw(layout(), beginMode, source, vertices, colour);
			}
		}
		vertices = 0;
	}

	private static void vertex(float x, float y, float z) {
		if (!inBegin) return;
		if (immediate.remaining() < STRIDE) {
			ByteBuffer larger = ByteBuffer.allocateDirect(immediate.capacity() * 2).order(ByteOrder.nativeOrder());
			immediate.flip();
			larger.put(immediate);
			immediate = larger;
		}
		float[] color = colourInVertices ? GL.currentColor : WHITE;
		float[] normal = GL.currentNormal;
		immediate.putFloat(x).putFloat(y).putFloat(z).putFloat(currentS).putFloat(currentT);
		immediate.put(unit(color[0])).put(unit(color[1])).put(unit(color[2])).put(unit(color[3]));
		immediate.put((byte) (normal[0] * 127f)).put((byte) (normal[1] * 127f)).put((byte) (normal[2] * 127f)).put((byte) 0);
		vertices++;
	}

	private static byte unit(float value) {
		return (byte) Math.max(0, Math.min(255, (int) (value * 255f + 0.5f)));
	}

	public static void glVertex2f(float x, float y) {
		vertex(x, y, 0f);
	}

	public static void glVertex2d(double x, double y) {
		vertex((float) x, (float) y, 0f);
	}

	public static void glVertex2i(int x, int y) {
		vertex(x, y, 0f);
	}

	public static void glVertex3f(float x, float y, float z) {
		vertex(x, y, z);
	}

	public static void glVertex3d(double x, double y, double z) {
		vertex((float) x, (float) y, (float) z);
	}

	public static void glVertex3i(int x, int y, int z) {
		vertex(x, y, z);
	}

	// ---- display lists: geometry only; state calls made while compiling apply immediately ----

	private static final Map<Integer, List<ListDraw>> LISTS = new HashMap<>();
	private static int nextList = 1;

	/**
	 * 一层正在编译的列表。
	 *
	 * <p>**display list 在 1.7.10 里是嵌套的**：{@code RenderGlobal:670} 给实体建了一个列表，而实体渲染时
	 * {@code ModelRenderer.compileDisplayList} 又会在它**内部**再 {@code glNewList} 一次。原来这里只有单个
	 * {@code compiling} 字段，嵌套时外层已经捕获的几何直接被丢掉，外层 {@code glEndList} 又因为字段已被内层清空而
	 * 什么都不做 —— 那个实体列表永远是空的，而内层模型列表的颜色簿记也被搅乱（盔甲/染色皮革颜色不对就是这么来的）。
	 * 现在按栈处理。
	 *
	 * <p>{@code colorAtStart} 是这层列表开始时的当前颜色：{@code hasColor} 只在**列表内部真的改过颜色**时才成立，
	 * 这样调用方在 {@code glCallList} 之前设的颜色（盔甲染色的 {@code glColor3f}）不会被列表重放时盖掉。
	 */
	private static final class CompileFrame {
		final int id;
		final boolean andExecute;
		final List<ListDraw> draws = new ArrayList<>(2);
		final boolean colorSetAtStart = GL.colorSet;
		final float[] colorAtStart = GL.currentColor.clone();

		CompileFrame(int id, boolean andExecute) {
			this.id = id;
			this.andExecute = andExecute;
		}
	}

	private static final java.util.ArrayDeque<CompileFrame> COMPILING = new java.util.ArrayDeque<>();

	public static int glGenLists(int range) {
		int first = nextList;
		nextList += Math.max(1, range);
		return first;
	}

	public static void glNewList(int list, int mode) {
		release(list);
		CompileFrame frame = new CompileFrame(list, mode == 0x1301); // 0x1301 = GL_COMPILE_AND_EXECUTE
		COMPILING.push(frame);
		// 这层列表自己录的颜色从"没设过"开始；外层的状态在 frame 里存着，glEndList 会还原。
		GL.colorSet = false;
	}

	public static void glEndList() {
		if (COMPILING.isEmpty()) return;
		CompileFrame frame = COMPILING.pop();
		LISTS.put(frame.id, frame.draws);
		if (!COMPILING.isEmpty()) {
			// 回到外层：外层在嵌套编译期间的颜色记录不能丢（它可能自己设过颜色）
			GL.colorSet = COMPILING.peek().colorSetAtStart;
		}
		if (frame.andExecute) glCallList(frame.id);
	}

	/** 排查用门闩：{@code -Dastatine.nomerge=true} 时退回逐条提交（默认开启合并）。 */
	private static final boolean MERGE_ENABLED = !Boolean.getBoolean("astatine.nomerge");
	/** 排查用探针：{@code -Dastatine.trace.lists=true} 时每次 glCallList 打一行。 */
	private static final boolean TRACE_LISTS = Boolean.getBoolean("astatine.trace.lists");
	private static int traceLists;

	public static void glCallList(int list) {
		List<ListDraw> draws = LISTS.get(list);
		if (draws == null) return;
		boolean pack = Shaderpacks.isWorldActive();
		if (!MERGE_ENABLED) {
			for (int i = 0, n = draws.size(); i < n; i++) {
				ListDraw draw = draws.get(i);
				if (draw.hasColor) GL.color(draw.red, draw.green, draw.blue, draw.alpha);
				if (pack) {
					WorldDraws.drawMesh(draw.mesh, draw.mode, draw.vertexColour);
				} else {
					Native.drawMesh(draw.mesh, draw.mode, draw.vertexColour);
				}
			}
			return;
		}
		if (TRACE_LISTS && traceLists++ < 200) {
			System.out.println("[list] id=" + list + " draws=" + draws.size() + " pack=" + pack);
		}
		// luka: 重放时把"状态完全相同 + 同一 pool 内顶点范围紧接"的连续若干条合成一次 DRAW_MESH_RANGE。
		// 判断交给 native（Native.meshMerge 拿得到 pool/layout/firstVertex），Java 只看它返回的合并顶点数。
		// 顺序不变：合并只吞掉相邻的 draw，任何一条不满足就先把前一段提交掉。
		ListDraw pending = null;
		ListDraw pendingLast = null;
		int pendingCount = 0;
		for (int i = 0, n = draws.size(); i < n; i++) {
			ListDraw draw = draws.get(i);
			// 只有列表自己设过颜色时才恢复（见 ListDraw）。调用方在 glCallList 之前设的颜色必须留着 ——
			// HitAfterimage / HitColor 就是那种写法，无条件覆盖会把它们冲成纯白。
			if (draw.hasColor) GL.color(draw.red, draw.green, draw.blue, draw.alpha);
			if (pending != null) {
				boolean sameState = pending.mode == draw.mode && pending.vertexColour == draw.vertexColour
					&& pending.hasColor == draw.hasColor
					&& (!draw.hasColor
						|| (pending.red == draw.red && pending.green == draw.green && pending.blue == draw.blue
							&& pending.alpha == draw.alpha));
				if (sameState && !pack) {
					long merged = Native.meshMerge(pending.mesh, pendingLast.mesh, draw.mesh);
					if (merged > 0L) {
						pendingCount = (int) merged;
						pendingLast = draw;
						continue;
					}
				}
				submitRun(pending, pendingCount, pack);
			}
			pending = draw;
			pendingLast = draw;
			pendingCount = 0;
		}
		if (pending != null) submitRun(pending, pendingCount, pack);
	}

	/** 一次提交 pending 起的连续范围；{@code mergedCount} 为 0 表示只有它自己。 */
	private static void submitRun(ListDraw first, int mergedCount, boolean pack) {
		if (mergedCount <= 0) {
			if (pack) {
				WorldDraws.drawMesh(first.mesh, first.mode, first.vertexColour); // luka: shader pack world pass
			} else {
				Native.drawMesh(first.mesh, first.mode, first.vertexColour);
			}
			return;
		}
		if (pack) {
			// shader pack 的 world pass 还没有 range 入口，退回逐条提交，行为保持不变
			WorldDraws.drawMesh(first.mesh, first.mode, first.vertexColour);
			return;
		}
		Native.drawMeshRange(first.mesh, first.mode, first.vertexColour, mergedCount);
	}

	public static void glDeleteLists(int list, int range) {
		for (int i = 0; i < range; i++) release(list + i);
	}

	private static void release(int list) {
		List<ListDraw> draws = LISTS.remove(list);
		if (draws == null) return;
		for (ListDraw draw : draws) GL.releaseMesh(draw.mesh);
	}

	/**
	 * One draw captured into a display list. {@code hasColor} says whether the list set a colour itself while it was
	 * being compiled: {@code RenderGlobal.renderClouds} puts {@code setColorRGBA_F} between {@code glNewList} and
	 * {@code glEndList} (so the compiled list owns that colour and every replay must restore it, or the clouds pulse
	 * once every 20 ticks), while {@code HitAfterimageRenderer}/{@code HitColorMod} set the colour *before* calling
	 * {@code glCallList} and compile a list that never set one (restoring white there is what turned the afterimage and
	 * the hurt flash pure white).
	 */
	private static final class ListDraw {
		final long mesh;
		final int mode;
		/** 这个列表的顶点里有没有真实颜色（录制时 Tessellator.hasColor）。false → 画色只能来自 glCallList 之前的 glColor。 */
		final boolean vertexColour;
		final boolean hasColor;
		final float red;
		final float green;
		final float blue;
		final float alpha;

		ListDraw(long mesh, int mode, CompileFrame frame, boolean vertexColour) {
			this.mesh = mesh;
			this.mode = mode;
			this.vertexColour = vertexColour;
			// 只有这层列表**自己**改过颜色才记：录制期间调过 glColor，且颜色与列表开始时的不同。
			// 这条判断就是盔甲/染色皮革的关键 —— RenderPlayer:73 在 glCallList 之前 glColor3f(染色)，
			// 那个颜色属于调用方，列表重放时必须留着，不能被"录制时恰好是它"这个巧合盖回去。
			this.hasColor = GL.colorSet && !sameColor(GL.currentColor, frame.colorAtStart);
			this.red = GL.currentColor[0];
			this.green = GL.currentColor[1];
			this.blue = GL.currentColor[2];
			this.alpha = GL.currentColor[3];
		}

		private static boolean sameColor(float[] a, float[] b) {
			return a[0] == b[0] && a[1] == b[1] && a[2] == b[2] && a[3] == b[3];
		}
	}

	/** While a display list is being compiled, stores the geometry in it and returns true. */
	public static boolean isCompiling() {
		return !COMPILING.isEmpty();
	}

	public static boolean captureDraw(int layout, int mode, long source, int count, boolean vertexColour) {
		CompileFrame frame = COMPILING.peek();
		if (frame == null) return false;
		frame.draws.add(new ListDraw(Native.uploadMesh(layout, source, count), mode, frame, vertexColour));
		return true;
	}

	// [probe] 静态表体积（-Dastatine.trace=true 打开，默认关）。只增不减的 map 就是"used memory 涨得飞快"的来源。
	private static long lastMapTraceMillis;

	private static void traceMapSizes() {
		long now = System.currentTimeMillis();
		if (now - lastMapTraceMillis < 10_000L) return;
		lastMapTraceMillis = now;
		System.out.println("[glmap] LISTS=" + LISTS.size()
			+ " nextList=" + nextList
			+ " TEXTURES=" + TEXTURES.size()
			+ " FRAMEBUFFERS=" + FRAMEBUFFERS.size()
			+ " RENDERBUFFERS=" + RENDERBUFFERS.size()
			+ " PROGRAMS=" + CUSTOM_PROGRAMS.size()
			+ " SHADERS=" + SHADER_SOURCES.size()
			+ " PROGRAM_SHADERS=" + PROGRAM_SHADERS.size()
			+ " PROGRAM_LOGS=" + PROGRAM_LOGS.size()
			+ " QUERIES=" + QUERIES.size()
			+ " PIXEL_BUFFERS=" + PIXEL_BUFFERS.size()
			+ " PENDING_READS=" + PENDING_READS.size()
			+ " COMPILING=" + COMPILING.size());
	}
	// ---- 1.7.10: what vanilla calls directly, since it has no GlStateManager ----

	public static void glColorMaterial(int face, int mode) {
		GL.colorMaterial(mode);
	}

	public static void glLogicOp(int operation) {
		GL.logicOp(operation);
	}

	public static void glFogi(int name, int value) {
		if (name == 0x0B65) { // GL_FOG_MODE
			GL.fogMode(value);
			if (Shaderpacks.isInitialized()) Shaderpacks.fogMode(value); // luka: shader pack fog uniforms
		} else if (name == 34138) { // GL_FOG_DISTANCE_MODE_NV
			GL.fogRadial(value == 34139);
		}
	}

	public static void glFogf(int name, float value) {
		switch (name) {
			case 0x0B62:
				GL.fogDensity(value);
				if (Shaderpacks.isInitialized()) Shaderpacks.fogDensity(value); // luka: shader pack fog uniforms
				break;
			case 0x0B63:
				GL.fogStart(value);
				if (Shaderpacks.isInitialized()) CapturedRenderingState.INSTANCE.setFogStart(value);
				break;
			case 0x0B64:
				GL.fogEnd(value);
				if (Shaderpacks.isInitialized()) CapturedRenderingState.INSTANCE.setFogEnd(value);
				break;

			default:
				break;
		}
	}

	public static void glFog(int name, FloatBuffer values) {
		if (name == 0x0B66) { // GL_FOG_COLOR
			int at = values.position();
			GL.fogColor(values.get(at), values.get(at + 1), values.get(at + 2), values.get(at + 3));
		}
	}

	public static void glLight(int light, int name, FloatBuffer values) {
		int at = values.position();
		GL.light(light, name, values.get(at), values.get(at + 1), values.get(at + 2), values.get(at + 3));
	}

	public static void glLightModel(int name, FloatBuffer values) {
		if (name == 0x0B53) { // GL_LIGHT_MODEL_AMBIENT
			int at = values.position();
			GL.lightModelAmbient(values.get(at), values.get(at + 1), values.get(at + 2), values.get(at + 3));
		}
	}

	public static void glTexGeni(int coordinate, int name, int value) {
		GL.texGenMode(coordinate - 0x2000, value);
	}

	public static void glTexGen(int coordinate, int name, FloatBuffer plane) {
		int at = plane.position();
		GL.texGenPlane(coordinate - 0x2000, name, plane.get(at), plane.get(at + 1), plane.get(at + 2), plane.get(at + 3));
	}

	public static void glCallLists(IntBuffer lists) {
		for (int i = lists.position(); i < lists.limit(); i++) {
			glCallList(lists.get(i));
		}
	}

	public static void glFlush() {
	}

	private static int proxyWidth;

	/**
	 * The overload vanilla's texture code uses: {@code TextureUtil.allocateTextureImpl} walks every level of the atlas
	 * ({@code for (i = 0; i <= mipmapLevels; i++) glTexImage2D(..., i, ...)} with a null buffer), {@code uploadTextureSub}
	 * fills them in through {@code glTexSubImage2D}. Only level 0 creates storage; the rest are mip levels of it.
	 */
	public static void glTexImage2D(int target, int level, int internalFormat, int width, int height, int border, int format, int type, IntBuffer pixels) {
		if (target == 0x8064) { // GL_PROXY_TEXTURE_2D: Minecraft.getMaxTextureSize probes this
			if (level == 0) proxyWidth = width;
			return;
		}
		if (level < 0) return;
		int name = TextureNames.current();
		Tex tex = TEXTURES.computeIfAbsent(name, key -> new Tex());
		if (level == 0) {
			tex.levels = mipLevels(tex, width, height);
			if (TRACE) {
				System.out.println("[trace] texImage2D-I name=" + name + " " + width + "x" + height + " levels="
					+ tex.levels + " maxLevel=" + tex.parameters.get(0x813D) + " minFilter=" + tex.parameters.get(0x2801)
					+ " pixels=" + (pixels == null ? "null" : "yes"));
			}
			if (!TextureNames.has(name)) create(name, tex);
			Native.textureAllocate(TextureNames.handle(name), width, height, tex.levels);
			tex.width = width;
			tex.height = height;
		} else if (tex.width <= 0 || !TextureNames.has(name)) {
			return; // a mip level without storage: nothing to write into
		}
		if (pixels != null) glTexSubImage2D(target, level, 0, 0, width, height, format, type, pixels);
	}

	public static void glTexSubImage2D(int target, int level, int x, int y, int width, int height, int format, int type, IntBuffer pixels) {
		Native.textureUploadActive(level, x, y, width, height, Memory.address(pixels));
	}

	public static float glGetTexParameterf(int target, int name) {
		Tex tex = TEXTURES.get(TextureNames.current());
		Float value = tex == null ? null : tex.parameters.get(name);
		return value == null ? 0f : value;
	}

	public static int glGetTexParameteri(int target, int name) {
		return (int) glGetTexParameterf(target, name);
	}

	public static void glGetTexImage(int target, int level, int format, int type, IntBuffer pixels) {
		long texture = Native.activeTexture();
		if (texture != 0L) {
			Native.readTexture(texture, Memory.address(pixels));
		}
	}

	public static void glReadPixels(int x, int y, int width, int height, int format, int type, IntBuffer pixels) {
		if (readBytes(width, height, format) > pixels.remaining() * 4L) return;
		long ticket = beginRead(x, y, width, height);
		if (ticket != 0L) Native.readbackFinish(ticket, format, packAlignment, Memory.address(pixels));
	}

	private static final int[] TESSELATOR_LAYOUTS = new int[16];

	/** Layout of Tesselator's 32-byte vertex records, with only the attributes that vertex actually has. */
	public static int tesselatorLayout(boolean textured, boolean colored, boolean normals, boolean brightness) {
		int key = (textured ? 1 : 0) | (colored ? 2 : 0) | (normals ? 4 : 0) | (brightness ? 8 : 0);
		int cached = TESSELATOR_LAYOUTS[key] - 1;
		if (cached >= 0) return cached;
		ByteBuffer scratch = ByteBuffer.allocateDirect(5 * 4 * 5).order(ByteOrder.nativeOrder());
		int elements = 1;
		// usage (0 position, 1 colour, 2 uv, 3 normal), type (0 float, 1 ubyte, 2 byte, 4 short), count, index, offset
		scratch.putInt(0).putInt(0).putInt(3).putInt(0).putInt(0);
		if (textured) {
			scratch.putInt(2).putInt(0).putInt(2).putInt(0).putInt(12);
			elements++;
		}
		if (colored) {
			scratch.putInt(1).putInt(1).putInt(4).putInt(0).putInt(20);
			elements++;
		}
		if (normals) {
			scratch.putInt(3).putInt(2).putInt(3).putInt(0).putInt(24);
			elements++;
		}
		if (brightness) {
			scratch.putInt(2).putInt(4).putInt(2).putInt(1).putInt(28);
			elements++;
		}
		int layout = Native.registerLayout(Memory.address(scratch), elements, 32);
		TESSELATOR_LAYOUTS[key] = layout + 1;
		return layout;
	}

	private static int positionTexLayout = -1;

	/** The layout of position xyz + uv vertices (20 bytes), registered once. */
	public static int positionTexLayout() {
		if (positionTexLayout < 0) {
			ByteBuffer scratch = ByteBuffer.allocateDirect(2 * 20).order(ByteOrder.nativeOrder());
			scratch.putInt(0).putInt(0).putInt(3).putInt(0).putInt(0);
			scratch.putInt(2).putInt(0).putInt(2).putInt(0).putInt(12);
			positionTexLayout = Native.registerLayout(Memory.address(scratch), 2, 20);
		}
		return positionTexLayout;
	}

	/** luka (2026-12-02): a kept mesh (TextMeshes), through the shader pack's world pass when one draws the world. */
	public static void drawKeptMesh(long mesh, int mode) {
		// 文字网格（positionTex 格式）顶点里没有颜色，画色只能来自调用方的 glColor。
		if (Shaderpacks.isWorldActive()) {
			WorldDraws.drawMesh(mesh, mode, false);
		} else {
			Native.drawMesh(mesh, mode, false);
		}
	}

	/** Draws vertices of position xyz and uv (20 bytes) as quads with the current colour; text uses this. */
	public static void drawPositionTex(ByteBuffer vertices, int count) {
		positionTexLayout();
		long source = Memory.address(vertices);
		if (!captureDraw(positionTexLayout, 7, source, count, false)) {
			if (Shaderpacks.isWorldActive()) {
				WorldDraws.draw(positionTexLayout, 7, source, count, false); // luka: shader pack world pass
			} else {
				Native.draw(positionTexLayout, 7, source, count, false);
			}
		}
	}

	// ---- 椤剁偣鏁扮粍锛圱essellator 鐨?VBO 璺緞锛?---
	//
	// 1.7.10 鐨?Tessellator.draw() 涓嶈蛋 glBegin/glVertex锛岃€屾槸鎶婃瘡涓《鐐规墦鍖呮垚 32 瀛楄妭銆?
	// 鐢?glVertexPointer/glTexCoordPointer/glColorPointer/glNormalPointer 鎸囧埌鍚屼竴鍧楀爢澶栧唴瀛樼殑涓嶅悓鍋忕Щ锛?
	// 鏈€鍚?glDrawArrays 涓€娆＄敾瀹岋細
	//   0  xyz  (float x3)   12  uv (float x2)   20  color (byte x4)
	//   24 normal (byte x3)  28 lightmap uv (short x2)
	// 杩欓噷鎶婅繖濂楁暟缁勮鍑烘潵锛岄€愰《鐐瑰杺鍥?immediate 璺緞锛坴ertex()锛夛紝
	// 浜庢槸 VBO 鍜?glBegin 涓ゆ潯璺叡鐢ㄥ悓涓€濂楃姸鎬佷笌鍛戒护娴侊紝鐢诲嚭鏉ョ殑涓滆タ瀹屽叏涓€鑷淬€?
	//
	// lightmap锛?8 澶勭殑閭ｅ short锛夊拰 immediate 璺緞涓€鏍峰鐞嗭細GLCompat 鐨勯《鐐规牸寮忛噷娌℃湁閫愰《鐐?lightmap锛?
	// 鍏夌収璐村浘浣滀负鍏ㄥ眬鐘舵€佺敱 GL.overlay / OpenGlHelper 璧扮殑鐙珛鍛戒护浼犱笅鍘汇€?

	private static long vertexArrayAddress;
	/** 椤剁偣鏁扮粍閭ｅ潡 buffer 鐨勬€诲瓧鑺傛暟锛涚敤鏉ュ垽鏂?first/count 鏄《鐐圭储寮曡繕鏄瓧鑺傚亸绉汇€?*/
	private static long vertexArrayBytes;
	private static int vertexArraySize = 3;
	private static int vertexArrayStride;
	private static long colorArrayAddress;
	private static int colorArraySize = 4;
	private static int colorArrayStride;
	private static boolean colorArrayNormalized;
	private static long normalArrayAddress;
	private static int normalArrayStride;
	private static final long[] texCoordArrayAddress = new long[8];
	private static final int[] texCoordArraySize = new int[8];
	private static final int[] texCoordArrayStride = new int[8];
	private static final long[] texCoordArrayBytes = new long[8];
	private static int clientActiveTexture;
	private static final java.util.Set<Integer> CLIENT_STATES = new java.util.HashSet<>();

	public static void glEnableClientState(int array) {
		CLIENT_STATES.add(array);
	}

	public static void glDisableClientState(int array) {
		CLIENT_STATES.remove(array);
	}

	public static void glClientActiveTexture(int texture) {
		clientActiveTexture = texture & 7;
	}

	public static void glVertexPointer(int size, int stride, FloatBuffer buffer) {
		vertexArrayAddress = Memory.address(buffer) + (long) buffer.position() * 4L;
		vertexArrayBytes = (long) buffer.capacity() * 4L;
		vertexArraySize = size;
		vertexArrayStride = stride > 0 ? stride : size * 4;
	}

	public static void glVertexPointer(int size, int type, int stride, long pointer) {
		// 杩欎釜閲嶈浇鏉ヨ嚜 VBO 璺緞锛歱ointer 鏄?VBO 鍐呯殑鍋忕Щ閲忥紙甯歌 0锛夛紝涓嶆槸鍐呭瓨鍦板潃銆?
		// 鎴戜滑娌℃硶浠庤繖閲岃鍒伴《鐐规暟鎹紝鎵€浠ユ爣璁颁负"鏃犻《鐐规暟缁?锛岃 glDrawArrays 鐩存帴璺宠繃锛?
		// 鍚﹀垯浼氭妸鍋忕Щ褰撳湴鍧€鍘昏 鈫?EXCEPTION_ACCESS_VIOLATION锛堝疄娴嬪穿鍦?Memory.getFloat锛夈€?
		if (pointer < 0x10000L) {
			vertexArrayAddress = 0L;
			return;
		}
		vertexArrayAddress = pointer;
		vertexArraySize = size;
		vertexArrayStride = stride > 0 ? stride : size * componentSize(type);
	}

	public static void glTexCoordPointer(int size, int stride, FloatBuffer buffer) {
		texCoordArrayAddress[clientActiveTexture] = Memory.address(buffer) + (long) buffer.position() * 4L;
		texCoordArrayBytes[clientActiveTexture] = (long) buffer.capacity() * 4L;
		texCoordArraySize[clientActiveTexture] = size;
		texCoordArrayStride[clientActiveTexture] = stride > 0 ? stride : size * 4;
	}

	public static void glTexCoordPointer(int size, int stride, ShortBuffer buffer) {
		texCoordArrayAddress[clientActiveTexture] = Memory.address(buffer) + (long) buffer.position() * 2L;
		texCoordArrayBytes[clientActiveTexture] = (long) buffer.capacity() * 2L;
		texCoordArraySize[clientActiveTexture] = size;
		texCoordArrayStride[clientActiveTexture] = stride > 0 ? stride : size * 2;
	}

	public static void glTexCoordPointer(int size, int type, int stride, long pointer) {
		texCoordArrayAddress[clientActiveTexture] = pointer;
		texCoordArraySize[clientActiveTexture] = size;
		texCoordArrayStride[clientActiveTexture] = stride > 0 ? stride : size * componentSize(type);
	}

	public static void glColorPointer(int size, boolean normalized, int stride, ByteBuffer buffer) {
		colorArrayAddress = Memory.address(buffer) + buffer.position();
		colorArraySize = size;
		colorArrayStride = stride > 0 ? stride : size;
		colorArrayNormalized = normalized;
	}

	public static void glNormalPointer(int stride, ByteBuffer buffer) {
		// Tessellator 浼犵殑鏄?3 涓湁绗﹀彿 byte锛涙闀夸负 0 鏃舵寜绱ф帓鐨?3 瀛楄妭绠?
		normalArrayAddress = Memory.address(buffer) + buffer.position();
		normalArrayStride = stride > 0 ? stride : 3;
	}

	public static void glNormalPointer(int type, int stride, long pointer) {
		normalArrayAddress = pointer;
		normalArrayStride = stride > 0 ? stride : 3 * componentSize(type);
	}

	/** shadersmod 鐨?ShadersTess 璧拌繖鏉★細娉曠嚎鏄?float銆?*/
	public static void glNormalPointer(int type, int stride, FloatBuffer buffer) {
		normalArrayAddress = Memory.address(buffer) + (long) buffer.position() * 4L;
		normalArrayStride = stride > 0 ? stride : 12;
	}

	public static void glDrawArrays(int mode, int first, int count) {

		if (vertexArrayAddress < 0x10000L || count <= 0) return;
		// first/count 鐨勪袱绉嶆潵婧愶細
		//   Tessellator.draw()          鈫?椤剁偣绱㈠紩锛坒irst=0, count=vertexCount锛?
		//   OptiFine 鐨?draw(int,int)   鈫?**瀛楄妭鍋忕Щ**锛坣*4 / n3*4锛?
		// 鍚庤€呭綋椤剁偣绱㈠紩鐢ㄤ細璁?address + first*stride 椋炲嚭缂撳啿鍖恒€佽鍫嗗鍐呭瓨鐩存帴宕?JVM
		// 锛堝疄娴?EXCEPTION_ACCESS_VIOLATION 鍦?Memory.getFloat锛夈€傛墍浠ユ寜鎬诲瓧鑺傛暟鍒ゆ柇锛?
		// 椤剁偣绱㈠紩绠楀嚭鐨勮寖鍥磋秴杩?buffer 鏃讹紝璁ゅ畾瀹冧滑鏄瓧鑺傚亸绉伙紝鎹㈢畻鍥為《鐐癸紱浠嶈秴鐣屽氨鏁存鏀惧純銆?
		if (first < 0) first = 0;
		int stride = vertexArrayStride > 0 ? vertexArrayStride : 32;
		if (vertexArrayBytes > 0L) {
			if ((long) (first + count) * stride > vertexArrayBytes) {
				first /= 32;
				count /= 32;
				if ((long) (first + count) * stride > vertexArrayBytes) return;
			}
		}
		boolean colors = colorArrayAddress != 0L && CLIENT_STATES.contains(0x8076); // GL_COLOR_ARRAY
		boolean normals = normalArrayAddress != 0L && CLIENT_STATES.contains(0x8075); // GL_NORMAL_ARRAY
		long texCoords = texCoordArrayAddress[clientActiveTexture];
		// 顶点色数组只有 Tessellator.hasColor 时才挂上；没有它时顶点里的颜色只是"当前 glColor 的拷贝"，
		// 不能当顶点自带颜色 —— 这个标志决定 native 用白还是用实时 glColor（盔甲/染色走的就是这条）。
		colourInVertices = colors;
		glBegin(mode);
		for (int i = 0; i < count; i++) {
			int index = first + i;
			if (vertexArrayBytes > 0L && (long) (index + 1) * vertexArrayStride > vertexArrayBytes) { continue; }
			long base = vertexArrayAddress + (long) index * vertexArrayStride;
			float x = Memory.getFloat(base);
			float y = vertexArraySize >= 2 ? Memory.getFloat(base + 4) : 0f;
			float z = vertexArraySize >= 3 ? Memory.getFloat(base + 8) : 0f;
			if (colors) {
				long at = colorArrayAddress + (long) index * colorArrayStride;
				float scale = colorArrayNormalized ? 1.0f / 255.0f : 1.0f;
				GL.currentColor[0] = (Memory.getByte(at) & 0xFF) * scale;
				GL.currentColor[1] = colorArraySize >= 2 ? (Memory.getByte(at + 1) & 0xFF) * scale : 1.0f;
				GL.currentColor[2] = colorArraySize >= 3 ? (Memory.getByte(at + 2) & 0xFF) * scale : 1.0f;
				GL.currentColor[3] = colorArraySize >= 4 ? (Memory.getByte(at + 3) & 0xFF) * scale : 1.0f;
			}
			if (normals) {
				long at = normalArrayAddress + (long) index * normalArrayStride;
				GL.currentNormal[0] = Memory.getByte(at) / 127.0f;
				GL.currentNormal[1] = Memory.getByte(at + 1) / 127.0f;
				GL.currentNormal[2] = Memory.getByte(at + 2) / 127.0f;
			}
			if (texCoords != 0L) {
				if (texCoordArrayBytes[clientActiveTexture] > 0L && (long) (index + 1) * texCoordArrayStride[clientActiveTexture] > texCoordArrayBytes[clientActiveTexture]) { continue; }
				long at = texCoords + (long) index * texCoordArrayStride[clientActiveTexture];
				currentS = Memory.getFloat(at);
				currentT = texCoordArraySize[clientActiveTexture] >= 2 ? Memory.getFloat(at + 4) : 0f;
			}
			vertex(x, y, z);
		}
		glEnd();
	}

	public static void glDrawElements(int mode, int count, int type, long indices) {
		// 涓?glVertexPointer(int,int,int,long) 鍚岀悊锛歩ndices 鏄?VBO 鍋忕Щ锛堝父瑙?0锛夛紝涓嶆槸鍐呭瓨鍦板潃
		if (vertexArrayAddress < 0x10000L || count <= 0 || indices < 0x10000L) return;
		// 涓?glDrawArrays 鍚岀悊锛氶《鐐规暟缁勭殑璇诲彇鑼冨洿涓嶈兘瓒呭嚭 buffer锛屽惁鍒欒鍫嗗鍐呭瓨鐩存帴宕?JVM
		int elementStride = vertexArrayStride > 0 ? vertexArrayStride : 32;
		if (vertexArrayBytes > 0L && (long) count * elementStride > vertexArrayBytes) return;
		int indexSize = componentSize(type);
		boolean colors = colorArrayAddress != 0L && CLIENT_STATES.contains(0x8076);
		boolean normals = normalArrayAddress != 0L && CLIENT_STATES.contains(0x8075);
		long texCoords = texCoordArrayAddress[clientActiveTexture];
		colourInVertices = colors;
		glBegin(mode);
		for (int i = 0; i < count; i++) {
			long indexAt = indices + (long) i * indexSize;
			int index;
			if (indexSize == 1) index = Memory.getByte(indexAt) & 0xFF;
			else if (indexSize == 2) index = Memory.getShort(indexAt) & 0xFFFF;
			else index = Memory.getInt(indexAt);
			if (vertexArrayBytes > 0L && (long) (index + 1) * vertexArrayStride > vertexArrayBytes) { continue; }
			long base = vertexArrayAddress + (long) index * vertexArrayStride;
			float x = Memory.getFloat(base);
			float y = vertexArraySize >= 2 ? Memory.getFloat(base + 4) : 0f;
			float z = vertexArraySize >= 3 ? Memory.getFloat(base + 8) : 0f;
			if (colors) {
				long at = colorArrayAddress + (long) index * colorArrayStride;
				float scale = colorArrayNormalized ? 1.0f / 255.0f : 1.0f;
				GL.currentColor[0] = (Memory.getByte(at) & 0xFF) * scale;
				GL.currentColor[1] = colorArraySize >= 2 ? (Memory.getByte(at + 1) & 0xFF) * scale : 1.0f;
				GL.currentColor[2] = colorArraySize >= 3 ? (Memory.getByte(at + 2) & 0xFF) * scale : 1.0f;
				GL.currentColor[3] = colorArraySize >= 4 ? (Memory.getByte(at + 3) & 0xFF) * scale : 1.0f;
			}
			if (normals) {
				long at = normalArrayAddress + (long) index * normalArrayStride;
				GL.currentNormal[0] = Memory.getByte(at) / 127.0f;
				GL.currentNormal[1] = Memory.getByte(at + 1) / 127.0f;
				GL.currentNormal[2] = Memory.getByte(at + 2) / 127.0f;
			}
			if (texCoords != 0L) {
				if (texCoordArrayBytes[clientActiveTexture] > 0L && (long) (index + 1) * texCoordArrayStride[clientActiveTexture] > texCoordArrayBytes[clientActiveTexture]) { continue; }
				long at = texCoords + (long) index * texCoordArrayStride[clientActiveTexture];
				currentS = Memory.getFloat(at);
				currentT = texCoordArraySize[clientActiveTexture] >= 2 ? Memory.getFloat(at + 4) : 0f;
			}
			vertex(x, y, z);
		}
		glEnd();
	}

	private static int componentSize(int type) {
		switch (type) {
			case 0x1400: // GL_BYTE
			case 0x1401: // GL_UNSIGNED_BYTE
				return 1;
			case 0x1402: // GL_SHORT
			case 0x1403: // GL_UNSIGNED_SHORT
				return 2;
			case 0x1406: // GL_FLOAT
				return 4;
			default:
				return 4;
		}
	}

	// ---- 鍥哄畾绠＄嚎娈嬬暀锛歏ulkan 鍚庣娌℃湁瀵瑰簲姒傚康锛岃褰曠姸鎬佹垨鐩存帴蹇界暐 ----

	public static void glFinish() {
		// 鎶婂懡浠ゆ祦绔嬪嵆浜ょ粰 native锛堢瓑浠蜂簬绛?GPU 鐢诲畬褰撳墠鍐呭锛?
		Native.flush();
	}

	public static void glHint(int target, int mode) {
		// 鎻愮ず绫荤殑锛屾棤 Vulkan 绛変环鐗?
	}

	public static void glPointSize(float size) {
		// 1.7.10 鐨勭偣绮剧伒璧?GL_POINTS锛屾湰娓叉煋鍣ㄦ寜 quad 鐢伙紱灏哄鐢遍《鐐瑰喅瀹?
	}

	public static void glLineStipple(int factor, short pattern) {
		// 铏氱嚎涓哄浐瀹氱绾跨壒鎬э紱Vulkan 鍚庣鐢诲疄绾?
	}

	public static void glAccum(int op, float value) {
		// 绱Н缂撳啿锛歁otionBlurMod 鐢紝Vulkan 鍚庣娌℃湁绱Н缂撳啿
	}

	public static void glTexEnvi(int target, int name, int value) {
		// 绾圭悊鐜锛圙L_MODULATE/GL_REPLACE 绛夛級锛氭湰娓叉煋鍣ㄧ殑 fixed_function 鐫€鑹插櫒鍥哄畾鐢?modulate
	}

	private static final java.util.Set<Integer> COMPILED_SHADERS = new java.util.HashSet<>();

	public static void glCompileShader(int shader) {
		// 鐪熸鐨勭炕璇戜笌缂栬瘧鍦?glLinkProgram 閲屽仛锛圕ustomProgram.link 鈫?native programCreate锛夛紱
		// 杩欓噷鍙涓?缂栬瘧杩?锛岃 glGetShaderi(COMPILE_STATUS) 鐨勫洖璇讳笌涔嬩竴鑷淬€?
		COMPILED_SHADERS.add(shader);
	}

	public static int glGetAttribLocation(int program, CharSequence name) {
		// 鑷畾涔?GLSL 绋嬪簭鍦ㄦ湰鍒嗘敮涓嶅彲鐢紙CustomProgram.link 鎭掑け璐ワ級锛屾墍浠ユ病鏈夐《鐐瑰睘鎬т綅缃?
		return -1;
	}

	public static void glGenerateMipmap(int target) {
		// mipmap 鐢?native 鍦?textureUpload 鏃舵寜 MAX_LEVEL/杩囨护鍙傛暟鑷鐢熸垚
	}

	// ---- Buffer 閲嶈浇锛?.7.10 閲屽悓涓€鎵硅皟鐢ㄦ湁鐨勪紶 IntBuffer 鏈夌殑浼?ByteBuffer/FloatBuffer ----

	public static void glBufferData(int target, java.nio.Buffer data, int usage) {
		// VBO 鏁版嵁鐩墠鍙澶у皬锛涢《鐐规暟鎹敱 glDrawArrays 璧?client-state 鏁扮粍閭ｆ潯璺鍘熷唴瀛?
		glBufferData(target, bufferBytes(data), usage);
	}

	public static void glGetTexImage(int target, int level, int format, int type, ByteBuffer pixels) {
		long texture = Native.activeTexture();
		if (texture != 0L) {
			Native.readTexture(texture, Memory.address(pixels));
		}
	}

	public static void glTexSubImage2D(int target, int level, int x, int y, int width, int height, int format, int type,
	                                   ByteBuffer pixels) {
		Native.textureUploadActive(level, x, y, width, height, Memory.address(pixels));
	}

	public static void glUniform2(int location, IntBuffer values) {
		setIntBuffer(location, 2, values);
	}

	private static long bufferBytes(java.nio.Buffer buffer) {
		int remaining = buffer.remaining();
		if (buffer instanceof FloatBuffer || buffer instanceof IntBuffer) {
			return (long) remaining * 4L;
		}
		if (buffer instanceof ShortBuffer) {
			return (long) remaining * 2L;
		}
		return remaining;
	}

	// ---- FBO 鐨?draw/read buffer 涓?GL 3.0 鐨勬墿灞曟灇涓?----
	// 鏈覆鏌撳櫒鐨?fixed_function 鍙啓涓€涓鑹查檮浠躲€佽鍥炵洰鏍囦篃鍙湁涓€涓紝鎵€浠ヨ繖浜涙槸璁板綍鎬х殑锛?
	// glGetStringi 渚?OptiFine 鏌ユ墿灞曞垪琛紝鍙湁绗?0 椤规湁鍊硷紙灏辨槸 GLCapabilities 鎶ョ殑閭ｄ覆锛夈€?

	public static void glDrawBuffer(int mode) {
	}

	public static void glReadBuffer(int mode) {
	}

	public static void glDrawBuffers(int buffer) {
	}

	public static void glDrawBuffers(IntBuffer buffers) {
	}

	public static String glGetStringi(int name, int index) {
		return index == 0 ? GLCapabilities.string(name) : "";
	}
}