package com.github.tvbox.osc.ui.fragment;

import android.content.Intent;
import android.view.View;

import com.github.tvbox.osc.R;
import com.github.tvbox.osc.ui.activity.AdvancedSettingActivity;
import com.github.tvbox.osc.ui.activity.SettingActivity;

/**
 * 主设置页：只保留普通用户看得懂、常用的选项，其余收进「高级设置」二级菜单。
 */
public class ModelSettingFragment extends BaseSettingsFragment {

    public static ModelSettingFragment newInstance() {
        return new ModelSettingFragment();
    }

    @Override
    protected int getLayoutResID() {
        return R.layout.fragment_model;
    }

    @Override
    protected void init() {
        initialFocusId = R.id.llApi;
        bindSettings();
        setClick(R.id.llAdvancedSettings, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                mActivity.startActivity(new Intent(mActivity, AdvancedSettingActivity.class));
            }
        });
        SettingActivity.callback = new SettingActivity.DevModeCallback() {
            @Override
            public void onChange() {
                // 主设置页不再隐藏调试项（已移到高级设置），回调保留兼容连按 0000 不报错
            }
        };
    }

    @Override
    public void onDestroyView() {
        SettingActivity.callback = null;
        super.onDestroyView();
    }
}
