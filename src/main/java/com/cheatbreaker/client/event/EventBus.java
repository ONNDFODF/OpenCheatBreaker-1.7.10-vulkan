package com.cheatbreaker.client.event;

import com.cheatbreaker.client.event.Event;
import com.cheatbreaker.client.util.Logging;
import java.util.ArrayList;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

public class EventBus {
    public ConcurrentHashMap<Class<? extends Event>, CopyOnWriteArrayList<Consumer>> listeners = new ConcurrentHashMap();

    /**
     * 事件类 → 「从它自己往上，直到 Event（不含）为止」的类链。
     * <p>
     * 原实现每次派发都现场 {@code event.getClass()} + {@code getSuperclass()} 走一遍，
     * 那是 native 调用；这里用 {@link ClassValue} 按类缓存，同一类只算一次。
     * 类链本身在 JVM 生命周期内不变，缓存安全。
     */
    private static final ClassValue<Class<?>[]> HIERARCHY = new ClassValue<Class<?>[]>() {
        @Override
        protected Class<?>[] computeValue(Class<?> type) {
            ArrayList<Class<?>> chain = new ArrayList<Class<?>>(4);

            for (Class<?> c = type; c != null && c != Event.class; c = c.getSuperclass()) {
                chain.add(c);
            }

            return chain.toArray(new Class<?>[chain.size()]);
        }
    };

    public <T extends Event> boolean checkClass(Class<T> clazz, Consumer<T> consumer) {
        CopyOnWriteArrayList<Consumer> copyOnWriteArrayList = this.listeners.get(clazz);
        return copyOnWriteArrayList != null && copyOnWriteArrayList.remove(consumer);
    }

    public <T extends Event> boolean checkClass2(Class<T> clazz2, Consumer<T> consumer) {
        return this.listeners.computeIfAbsent(clazz2, clazz -> new CopyOnWriteArrayList()).add(consumer);
    }

    /**
     * 这个方法的事件（含其父类）到底有没有监听者。
     * <p>
     * 高频调用点（{@code Tessellator.setColorOpaque} 每个方块面一次、
     * {@code FontRenderer.renderString} 每个字符串一次）先用它问一句：
     * 没人关心就直接走原始逻辑，连事件对象都不用建。
     * <p>
     * 这里读的是 {@link #listeners} 的实时状态，不做独立计数缓存 ——
     * 计数缓存和注册/注销的并发窗口一旦对不上，就会变成「事件被静默吞掉」，
     * 那是功能性 bug，为省几十纳秒不值得。
     */
    public boolean hasListeners(Class<?> clazz) {
        if (clazz == null) {
            return false;
        }

        Class<?>[] chain = HIERARCHY.get(clazz);

        for (int i = 0; i < chain.length; i++) {
            CopyOnWriteArrayList<Consumer> copyOnWriteArrayList = this.listeners.get(chain[i]);
            if (copyOnWriteArrayList != null && !copyOnWriteArrayList.isEmpty()) {
                return true;
            }
        }

        return false;
    }

    public void handleEvent(Event event) {
        try {
            Class<?>[] chain = HIERARCHY.get(event.getClass());

            for (int i = 0; i < chain.length; i++) {
                CopyOnWriteArrayList<Consumer> copyOnWriteArrayList = this.listeners.get(chain[i]);
                if (copyOnWriteArrayList == null) continue;
                // CopyOnWriteArrayList.forEach 内部就是数组索引循环，不产生迭代器
                copyOnWriteArrayList.forEach(consumer -> consumer.accept(event));
            }
        }
        catch (Exception exception) {
            Logging.error("EventBus [" + event.getClass() + "]", new Object[0]);
            exception.printStackTrace();
        }
    }
}
