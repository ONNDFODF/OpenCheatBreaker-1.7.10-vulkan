package net.minecraft.client.shader;

import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.util.JsonException;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

public class ShaderLinkHelper {
    public static Logger logger = LogManager.getLogger();
    public static ShaderLinkHelper staticShaderLinkHelper;

    public static void setNewStaticShaderLinkHelper() {
        staticShaderLinkHelper = new ShaderLinkHelper();
    }

    public static ShaderLinkHelper getStaticShaderLinkHelper() {
        // 原版要等 EntityRenderer.updateRenderer() 走到才 new，而 ShaderGroup 的构造
        // （比如 Motion Blur 在 tick 里 reloadMotionBlurShader）可能比那一步更早，
        // 于是拿到 null 直接 NPE，报成 "Invalid shaders/program/xxx.json"。
        // 这里改成懒创建：谁先要用谁建，updateRenderer 那边的判空也就不再是必要条件。
        if (staticShaderLinkHelper == null) {
            staticShaderLinkHelper = new ShaderLinkHelper();
        }

        return staticShaderLinkHelper;
    }

    public void deleteShader(ShaderManager shaderManager) {
        shaderManager.getFragmentShaderLoader().deleteShader(shaderManager);
        shaderManager.getVertexShaderLoader().deleteShader(shaderManager);
        OpenGlHelper.glDeleteProgram(shaderManager.getProgram());
    }

    public int createProgram() throws JsonException {
        int glCreateProgram = OpenGlHelper.glCreateProgram();
        if (glCreateProgram <= 0) {
            throw new JsonException("Could not create shader program (returned program ID " + glCreateProgram + ")");
        } else {
            return glCreateProgram;
        }
    }

    public void linkProgram(ShaderManager manager) {
        manager.getFragmentShaderLoader().attachShader(manager);
        manager.getVertexShaderLoader().attachShader(manager);
        OpenGlHelper.glLinkProgram(manager.getProgram());
        int glGetProgrami = OpenGlHelper.glGetProgrami(manager.getProgram(), OpenGlHelper.GL_LINK_STATUS);
        if (glGetProgrami == 0) {
            logger.warn(
                "Error encountered when linking program containing VS "
                    + manager.getVertexShaderLoader().getShaderFilename()
                    + " and FS "
                    + manager.getFragmentShaderLoader().getShaderFilename()
                    + ". Log output:"
            );
            logger.warn(OpenGlHelper.glGetProgramInfoLog(manager.getProgram(), 32768));
        }
    }
}
