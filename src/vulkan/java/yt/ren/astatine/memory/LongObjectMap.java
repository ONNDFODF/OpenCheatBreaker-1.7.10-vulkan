package yt.ren.astatine.memory;

import java.util.ArrayList;
import java.util.List;

/**
 * 以 long 为键的开放寻址哈希表（线性探测 + 扩容）。
 * 渲染路径上大量的 id → 对象映射（显示列表、纹理、framebuffer）用它，
 * 避免 Long 装箱。上游是 Kotlin 的 {@code operator get/set}，这里换成 get/put，调用点不变。
 */
public final class LongObjectMap<T> {
	private long[] keys;
	private Object[] values;
	private boolean[] used;
	private int size;

	public LongObjectMap() {
		this(256);
	}

	public LongObjectMap(int capacity) {
		int rounded = Integer.highestOneBit(Math.max(16, capacity - 1)) << 1;
		keys = new long[rounded];
		values = new Object[rounded];
		used = new boolean[rounded];
	}

	@SuppressWarnings("unchecked")
	public T get(long key) {
		int mask = keys.length - 1;
		int index = mix(key) & mask;
		while (used[index]) {
			if (keys[index] == key) {
				return (T) values[index];
			}
			index = (index + 1) & mask;
		}
		return null;
	}

	public void put(long key, T value) {
		if ((size + 1) * 2 > keys.length) {
			grow();
		}
		insert(key, value);
	}

	@SuppressWarnings("unchecked")
	public T remove(long key) {
		int mask = keys.length - 1;
		int index = mix(key) & mask;
		while (used[index]) {
			if (keys[index] == key) {
				T removed = (T) values[index];
				used[index] = false;
				values[index] = null;
				size--;
				// 把后面同簇的元素往前搬，保持线性探测的正确性
				int next = (index + 1) & mask;
				while (used[next]) {
					long movedKey = keys[next];
					Object movedValue = values[next];
					used[next] = false;
					values[next] = null;
					size--;
					insert(movedKey, movedValue);
					next = (next + 1) & mask;
				}
				return removed;
			}
			index = (index + 1) & mask;
		}
		return null;
	}

	public void clear() {
		java.util.Arrays.fill(used, false);
		java.util.Arrays.fill(values, null);
		size = 0;
	}

	public int size() {
		return size;
	}

	@SuppressWarnings("unchecked")
	public List<T> valuesSnapshot() {
		List<T> result = new ArrayList<>(size);
		for (int i = 0; i < keys.length; i++) {
			if (used[i]) {
				result.add((T) values[i]);
			}
		}
		return result;
	}

	private void insert(long key, Object value) {
		int mask = keys.length - 1;
		int index = mix(key) & mask;
		while (used[index] && keys[index] != key) {
			index = (index + 1) & mask;
		}
		if (!used[index]) {
			size++;
		}
		used[index] = true;
		keys[index] = key;
		values[index] = value;
	}

	private void grow() {
		long[] oldKeys = keys;
		Object[] oldValues = values;
		boolean[] oldUsed = used;
		keys = new long[oldKeys.length * 2];
		values = new Object[oldKeys.length * 2];
		used = new boolean[oldKeys.length * 2];
		size = 0;
		for (int i = 0; i < oldKeys.length; i++) {
			if (oldUsed[i]) {
				insert(oldKeys[i], oldValues[i]);
			}
		}
	}

	private static int mix(long key) {
		long hash = key * -0x61c8864680b583ebL;
		return (int) (hash ^ (hash >>> 32));
	}
}
