package yt.ren.astatine;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;

/**
 * 加载 Vulkan 渲染器的 native 库。
 *
 * <p>上游靠 FabricLoader 拿 gameDir；OpenCheatBreaker 没有 Fabric，所以这里改成本地约定：
 * <ol>
 *   <li>{@code -Dastatine.native=<dll 绝对路径>}：开发时直接用 build 出来的 dll；</li>
 *   <li>否则从 classpath 的 {@code /natives/<os>-<arch>/<libname>}（打进 jar）解压到
 *       {@code -Dastatine.natives=<目录>}（默认 {@code astatine/natives}）再加载。</li>
 * </ol>
 */
public final class NativeLoader {
	private static volatile boolean loaded;

	private NativeLoader() {
	}

	public static synchronized void load() {
		if (loaded) {
			return;
		}

		String explicit = System.getProperty("astatine.native");
		if (explicit != null && !explicit.isEmpty()) {
			System.load(Paths.get(explicit).toAbsolutePath().toString());
			loaded = true;
			return;
		}

		String platform = os() + "-" + arch();
		String name = System.mapLibraryName("astatine");
		String resource = "/natives/" + platform + "/" + name;

		byte[] bytes;
		try (InputStream in = NativeLoader.class.getResourceAsStream(resource)) {
			if (in == null) {
				throw new UnsatisfiedLinkError(
					"no native renderer for " + platform + " (" + resource + "); "
						+ "pass -Dastatine.native=<path to " + name + ">");
			}
			// 项目是 release 8，InputStream.readAllBytes() 是 Java 9+，这里手工读
			java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream();
			byte[] chunk = new byte[8192];
			int read;
			while ((read = in.read(chunk)) != -1) {
				buffer.write(chunk, 0, read);
			}
			bytes = buffer.toByteArray();
		} catch (IOException error) {
			throw new UnsatisfiedLinkError("cannot read " + resource + ": " + error);
		}

		Path directory = Paths.get(System.getProperty("astatine.natives", "astatine/natives")).toAbsolutePath();
		try {
			Files.createDirectories(directory);
			Path target = directory.resolve(name);
			if (!Files.exists(target) || !java.util.Arrays.equals(Files.readAllBytes(target), bytes)) {
				Path temporary = Files.createTempFile(directory, "astatine", ".tmp");
				Files.write(temporary, bytes);
				Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
			}
			System.load(target.toString());
		} catch (IOException error) {
			throw new UnsatisfiedLinkError("cannot unpack " + resource + " to " + directory + ": " + error);
		}
		loaded = true;
	}

	public static boolean isLoaded() {
		return loaded;
	}

	private static String os() {
		String name = System.getProperty("os.name").toLowerCase();
		if (name.startsWith("windows")) {
			return "windows";
		}
		if (name.startsWith("mac") || name.contains("darwin")) {
			return "macos";
		}
		return "linux";
	}

	private static String arch() {
		String arch = System.getProperty("os.arch").toLowerCase();
		if ("aarch64".equals(arch) || "arm64".equals(arch)) {
			return "arm64";
		}
		return "x64";
	}
}
