package yt.ren.astatine.memory;

import java.lang.reflect.Field;
import java.nio.Buffer;
import sun.misc.Unsafe;

/**
 * 直接内存访问。
 *
 * <p>上游用 LWJGL3 的 {@code org.lwjgl.system.MemoryUtil}。1.7.10 的 OpenCheatBreaker 跑在 LWJGL2 上，
 * 同一个进程里再塞一份 LWJGL3 会和 LWJGL2 抢同名的 {@code lwjgl.dll}，所以这里改用
 * {@link sun.misc.Unsafe}：没有额外 native 依赖，而且 GLCompat 只用到
 * {@code memAddress0 / memAddress / memByteBuffer} 三个方法，用这里的方法一一对应就够。
 *
 * <p>注意：{@link #address(Buffer)} 读的是 {@code java.nio.Buffer.address} 私有字段，
 * JDK 17+ 需要给 JVM 加 {@code --add-opens java.base/java.nio=ALL-UNNAMED}，
 * 项目里的 runGame / release java.args 已经带上。
 */
public final class Memory {
	private static final Unsafe UNSAFE;
	private static final long BUFFER_ADDRESS;
	private static final long INT_ARRAY_BASE;
	private static final long BYTE_ARRAY_BASE;
	private static final long FLOAT_ARRAY_BASE;
	private static final long CHAR_ARRAY_BASE;

	static {
		try {
			Field theUnsafe = Unsafe.class.getDeclaredField("theUnsafe");
			theUnsafe.setAccessible(true);
			UNSAFE = (Unsafe) theUnsafe.get(null);
			BUFFER_ADDRESS = UNSAFE.objectFieldOffset(Buffer.class.getDeclaredField("address"));
			INT_ARRAY_BASE = UNSAFE.arrayBaseOffset(int[].class);
			BYTE_ARRAY_BASE = UNSAFE.arrayBaseOffset(byte[].class);
			FLOAT_ARRAY_BASE = UNSAFE.arrayBaseOffset(float[].class);
			CHAR_ARRAY_BASE = UNSAFE.arrayBaseOffset(char[].class);
		} catch (ReflectiveOperationException error) {
			throw new ExceptionInInitializerError(error);
		}
	}

	private Memory() {
	}

	public static long allocate(long bytes) {
		return UNSAFE.allocateMemory(bytes);
	}

	/** 给 GLCapabilities 用：Unsafe.allocateInstance 造一个不跑构造器的 ContextCapabilities。 */
	public static Unsafe unsafe() {
		return UNSAFE;
	}

	public static void free(long address) {
		UNSAFE.freeMemory(address);
	}

	/** 等价于 LWJGL3 的 {@code MemoryUtil.memAddress0}：取 NIO buffer 的绝对地址。 */
	public static long address(Buffer buffer) {
		return UNSAFE.getLong(buffer, BUFFER_ADDRESS);
	}

	public static byte getByte(long address) {
		return UNSAFE.getByte(address);
	}

	public static int getInt(long address) {
		return UNSAFE.getInt(address);
	}

	public static long getLong(long address) {
		return UNSAFE.getLong(address);
	}

	public static float getFloat(long address) {
		return UNSAFE.getFloat(address);
	}

	public static char getChar(long address) {
		return UNSAFE.getChar(address);
	}

	public static short getShort(long address) {
		return UNSAFE.getShort(address);
	}

	public static void putByte(long address, byte value) {
		UNSAFE.putByte(address, value);
	}

	public static void putChar(long address, char value) {
		UNSAFE.putChar(address, value);
	}

	public static void putInt(long address, int value) {
		UNSAFE.putInt(address, value);
	}

	public static void putLong(long address, long value) {
		UNSAFE.putLong(address, value);
	}

	public static void putFloat(long address, float value) {
		UNSAFE.putFloat(address, value);
	}

	public static void copy(long source, long destination, long bytes) {
		UNSAFE.copyMemory(source, destination, bytes);
	}

	public static void copy(int[] source, int index, long destination, int count) {
		UNSAFE.copyMemory(source, INT_ARRAY_BASE + ((long) index << 2), null, destination, (long) count << 2);
	}

	public static void copy(byte[] source, long destination) {
		UNSAFE.copyMemory(source, BYTE_ARRAY_BASE, null, destination, source.length);
	}

	public static void copy(float[] source, long destination) {
		UNSAFE.copyMemory(source, FLOAT_ARRAY_BASE, null, destination, (long) source.length << 2);
	}

	public static void copy(char[] source, long destination) {
		UNSAFE.copyMemory(source, CHAR_ARRAY_BASE, null, destination, (long) source.length << 1);
	}

	public static void copy(long source, byte[] destination) {
		UNSAFE.copyMemory(null, source, destination, BYTE_ARRAY_BASE, destination.length);
	}

	public static void copy(long source, float[] destination, int count) {
		UNSAFE.copyMemory(null, source, destination, FLOAT_ARRAY_BASE, (long) count << 2);
	}

	public static void copy(long source, int[] destination, int count) {
		UNSAFE.copyMemory(null, source, destination, INT_ARRAY_BASE, (long) count << 2);
	}

	public static void fill(long address, long bytes, byte value) {
		UNSAFE.setMemory(address, bytes, value);
	}

	/**
	 * 等价于 LWJGL3 的 {@code MemoryUtil.memAddress}：GLCompat 的所有调用点都走这里。
	 * （上游还用 {@code memByteBuffer}，本项目没有调用点，所以没有实现。）
	 */
	public static long address(java.nio.ByteBuffer buffer) {
		return UNSAFE.getLong(buffer, BUFFER_ADDRESS);
	}
}
