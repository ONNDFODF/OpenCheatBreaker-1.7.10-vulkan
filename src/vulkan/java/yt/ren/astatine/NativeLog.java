package yt.ren.astatine;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * native 侧回调进来的日志出口（符号名 {@code Java_yt_ren_astatine_NativeLog_log}）。
 * 上游是 Kotlin object；Java 这里用同名 class + 静态方法，JNI 查找规则一致。
 */
public final class NativeLog {
	private static final Logger LOGGER = LogManager.getLogger("Astatine/Native");

	private NativeLog() {
	}

	public static void log(int level, String message) {
		switch (level) {
			case 0:
				LOGGER.debug(message);
				break;
			case 1:
				LOGGER.info(message);
				break;
			case 2:
				LOGGER.warn(message);
				break;
			default:
				LOGGER.error(message);
				break;
		}
	}
}
