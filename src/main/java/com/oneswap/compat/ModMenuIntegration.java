package com.oneswap.compat;

import com.oneswap.gui.OneSwapConfigScreen;
import com.terraformersmc.modmenu.api.ConfigScreenFactory;
import com.terraformersmc.modmenu.api.ModMenuApi;

/**
 * Mod Menu 接入点。
 *
 * <p>Mod Menu 会读取 fabric.mod.json 里 {@code modmenu} 入口点声明的实现类，
 * 在模组列表里给本模组挂一个齿轮按钮，点开就是 {@link OneSwapConfigScreen}。</p>
 *
 * <p>这个类只在 Mod Menu 调用时才会被加载，所以 Mod Menu 没装也不影响模组运行——
 * 编译期依赖是 compileOnly，不会被打进 jar，也不会成为运行期前置。</p>
 */
public final class ModMenuIntegration implements ModMenuApi {
    @Override
    public ConfigScreenFactory<?> getModConfigScreenFactory() {
        return OneSwapConfigScreen::new;
    }
}
