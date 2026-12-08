package com.cheatbreaker.client.audio;

import paulscode.sound.Channel;
import paulscode.sound.SoundSystemException;
import paulscode.sound.libraries.LibraryJavaSound;

/**
 * {@code LibraryJavaSound} 的替代品，唯一的区别是 channel 换成 {@link PatchedChannelJavaSound}。
 *
 * <p>{@code ChannelJavaSound} 在第三方 jar 里，直接改要么打补丁 jar、要么和原 jar 同名冲突（classpath 顺序一换行为就变）。
 * 所以这里继承而不是替换：{@code LibraryJavaSound.createChannel(int)} 是 {@code protected}，覆写它就够，
 * 原 jar 一个字节不动，类名也不冲突。
 *
 * <p>用 {@code SoundManager} 里的 {@code SoundSystemConfig.addLibrary(PatchedLibraryJavaSound.class)} 挂上去。
 * {@code JavaSoundMixer} 通过反射读的 {@code LibraryJavaSound.myMixer} 是静态字段、被继承，那条路不受影响。
 */
public class PatchedLibraryJavaSound extends LibraryJavaSound {
	public PatchedLibraryJavaSound() throws SoundSystemException {
		super();
	}

	@Override
	protected Channel createChannel(int channelType) {
		return new PatchedChannelJavaSound(channelType, getMixer());
	}
}
