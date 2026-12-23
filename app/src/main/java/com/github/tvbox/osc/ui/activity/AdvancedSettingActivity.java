package com.github.tvbox.osc.ui.activity;

import com.github.tvbox.osc.R;
import com.github.tvbox.osc.base.BaseActivity;
import com.github.tvbox.osc.ui.fragment.AdvancedSettingFragment;

/**
 * 高级设置二级菜单，按返回键回到主设置页。
 */
public class AdvancedSettingActivity extends BaseActivity {

    @Override
    protected int getLayoutResID() {
        return R.layout.activity_advanced_setting;
    }

    @Override
    protected void init() {
        getSupportFragmentManager().beginTransaction()
                .replace(R.id.advancedContainer, AdvancedSettingFragment.newInstance())
                .commitAllowingStateLoss();
    }
}
