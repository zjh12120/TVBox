package com.github.tvbox.osc.ui.fragment;

import com.github.tvbox.osc.R;

/**
 * 高级设置二级页：解码、渲染、WebView、安全DNS、缓存、调试与维护项。
 */
public class AdvancedSettingFragment extends BaseSettingsFragment {

    public static AdvancedSettingFragment newInstance() {
        return new AdvancedSettingFragment();
    }

    @Override
    protected int getLayoutResID() {
        return R.layout.fragment_advanced_setting;
    }

    @Override
    protected void init() {
        initialFocusId = R.id.llMediaSetting;
        bindSettings();
    }
}
