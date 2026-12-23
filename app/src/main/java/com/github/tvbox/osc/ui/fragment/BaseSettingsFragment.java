package com.github.tvbox.osc.ui.fragment;

import android.content.DialogInterface;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.constraintlayout.widget.ConstraintLayout;
import androidx.recyclerview.widget.DiffUtil;

import com.github.tvbox.osc.R;
import com.github.tvbox.osc.api.ApiConfig;
import com.github.tvbox.osc.base.BaseActivity;
import com.github.tvbox.osc.base.BaseLazyFragment;
import com.github.tvbox.osc.bean.MoreSourceBean;
import com.github.tvbox.osc.bean.SourceBean;
import com.github.tvbox.osc.player.thirdparty.Kodi;
import com.github.tvbox.osc.player.thirdparty.MXPlayer;
import com.github.tvbox.osc.player.thirdparty.ReexPlayer;
import com.github.tvbox.osc.ui.activity.HomeActivity;
import com.github.tvbox.osc.ui.adapter.ApiHistoryDialogAdapter;
import com.github.tvbox.osc.ui.adapter.SelectDialogAdapter;
import com.github.tvbox.osc.ui.dialog.AboutDialog;
import com.github.tvbox.osc.ui.dialog.ApiDialog;
import com.github.tvbox.osc.ui.dialog.ApiHistoryDialog;
import com.github.tvbox.osc.ui.dialog.BackupDialog;
import com.github.tvbox.osc.ui.dialog.HomeIconDialog;
import com.github.tvbox.osc.ui.dialog.MediaSettingDialog;
import com.github.tvbox.osc.ui.dialog.ResetDialog;
import com.github.tvbox.osc.ui.dialog.SelectDialog;
import com.github.tvbox.osc.ui.dialog.XWalkInitDialog;
import com.github.tvbox.osc.util.AutoChangeManager;
import com.github.tvbox.osc.util.FastClickCheckUtil;
import com.github.tvbox.osc.util.HawkConfig;
import com.github.tvbox.osc.util.HistoryHelper;
import com.github.tvbox.osc.util.MoreSourceManager;
import com.github.tvbox.osc.util.OkGoHelper;
import com.github.tvbox.osc.util.PlayerHelper;
import com.lzy.okgo.OkGo;
import com.lzy.okgo.callback.FileCallback;
import com.lzy.okgo.model.Progress;
import com.lzy.okgo.model.Response;
import com.orhanobut.hawk.Hawk;
import com.owen.tvrecyclerview.widget.TvRecyclerView;
import com.owen.tvrecyclerview.widget.V7GridLayoutManager;

import org.greenrobot.eventbus.EventBus;
import org.jetbrains.annotations.NotNull;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

import me.jessyan.autosize.utils.AutoSizeUtils;
import okhttp3.HttpUrl;
import tv.danmaku.ijk.media.player.IjkMediaPlayer;

import com.github.tvbox.osc.util.HawkUtils;

/**
 * 设置项公共绑定逻辑：主设置页与高级设置二级页共用，所有视图按存在与否空安全绑定。
 */
public abstract class BaseSettingsFragment extends BaseLazyFragment {
    private TextView tvDebugOpen;
    private TextView tvApi;
    // Home Section
    private TextView tvHomeApi;
    private TextView tvHomeDefaultShow;
    private TextView tvHomeShow;
    private TextView tvHomeIcon;
    private TextView tvHomeRec;
    private TextView tvHomeNum;

    // Player Section
    private TextView tvShowPreviewText;
    private TextView tvScale;
    private TextView tvPlay;
    private TextView tvVideoPurifyText;
    private TextView tvAutoChangeText;
    private TextView tvPlayCacheText;
    private TextView tvMoreSource;

    // System Section
    private TextView tvLocale;
    private TextView tvTheme;
    private TextView tvRender;
    private TextView tvParseWebView;
    private TextView tvSearchView;
    private TextView tvDns;
    private TextView tvFastSearchText;

    protected int initialFocusId = R.id.llHomeApi;

    protected void setClick(int viewId, View.OnClickListener listener) {
        View v = findViewById(viewId);
        if (v != null) v.setOnClickListener(listener);
    }

    protected void setTxt(TextView tv, CharSequence text) {
        if (tv != null) tv.setText(text == null ? "" : text);
    }

    protected void setTxt(int viewId, CharSequence text) {
        setTxt((TextView) findViewById(viewId), text);
    }

    protected void bindSettings() {

        tvFastSearchText = findViewById(R.id.showFastSearchText);
        setTxt(tvFastSearchText, Hawk.get(HawkConfig.FAST_SEARCH_MODE, false) ? "开启" : "关闭");
        tvDebugOpen = findViewById(R.id.tvDebugOpen);
        setTxt(tvDebugOpen, Hawk.get(HawkConfig.DEBUG_OPEN, false) ? "开启" : "关闭");
        tvApi = findViewById(R.id.tvApi);
        setTxt(tvApi, Hawk.get(HawkConfig.API_URL, ""));
        // Home Section
        tvHomeApi = findViewById(R.id.tvHomeApi);
        SourceBean bindHomeSource = ApiConfig.get().getHomeSourceBean();
        setTxt(tvHomeApi, bindHomeSource == null ? "" : bindHomeSource.getName());
        tvHomeShow = findViewById(R.id.tvHomeShow);
        setTxt(tvHomeShow, Hawk.get(HawkConfig.HOME_SHOW_SOURCE, false) ? "开启" : "关闭");
        tvHomeRec = findViewById(R.id.tvHomeRec);
        setTxt(tvHomeRec, getHomeRecName(Hawk.get(HawkConfig.HOME_REC, 0)));
        tvHomeNum = findViewById(R.id.tvHomeNum);
        setTxt(tvHomeNum, HistoryHelper.getHomeRecName(Hawk.get(HawkConfig.HOME_NUM, 0)));
        // Player Section
        tvShowPreviewText = findViewById(R.id.showPreviewText);
        setTxt(tvShowPreviewText, Hawk.get(HawkConfig.SHOW_PREVIEW, true) ? "开启" : "关闭");
        tvScale = findViewById(R.id.tvScaleType);
        setTxt(tvScale, PlayerHelper.getScaleName(Hawk.get(HawkConfig.PLAY_SCALE, 0)));
        tvPlay = findViewById(R.id.tvPlay);
        setTxt(tvPlay, PlayerHelper.getPlayerName(Hawk.get(HawkConfig.PLAY_TYPE, 0)));
        tvVideoPurifyText = findViewById(R.id.tvVideoPurifyText);
        setTxt(tvVideoPurifyText, Hawk.get(HawkConfig.VIDEO_PURIFY, true) ? "开启" : "关闭");
        tvAutoChangeText = findViewById(R.id.tvAutoChangeText);
        setTxt(tvAutoChangeText, Hawk.get(HawkConfig.AUTO_CHANGE_SOURCE, true) ? "开启" : "关闭");
        tvPlayCacheText = findViewById(R.id.tvPlayCacheText);
        setTxt(tvPlayCacheText, Hawk.get(HawkConfig.PLAY_URL_CACHE, true) ? "开启" : "关闭");
        tvMoreSource = findViewById(R.id.tvMoreSource);
        refreshMoreSourceText();
        // System Section
        tvLocale = findViewById(R.id.tvLocale);
        setTxt(tvLocale, getLocaleView(Hawk.get(HawkConfig.HOME_LOCALE, 0)));
        tvTheme = findViewById(R.id.tvTheme);
        setTxt(tvTheme, getThemeView(Hawk.get(HawkConfig.THEME_SELECT, 0)));
        tvRender = findViewById(R.id.tvRenderType);
        setTxt(tvRender, PlayerHelper.getRenderName(Hawk.get(HawkConfig.PLAY_RENDER, 0)));
        tvParseWebView = findViewById(R.id.tvParseWebView);
        setTxt(tvParseWebView, Hawk.get(HawkConfig.PARSE_WEBVIEW, true) ? "系统自带" : "XWalkView");
        tvSearchView = findViewById(R.id.tvSearchView);
        setTxt(tvSearchView, getSearchView(Hawk.get(HawkConfig.SEARCH_VIEW, 0)));
        tvDns = findViewById(R.id.tvDns);
        setTxt(tvDns, getDohName());
        tvHomeDefaultShow = findViewById(R.id.tvHomeDefaultShow);
        setTxt(tvHomeDefaultShow, Hawk.get(HawkConfig.HOME_DEFAULT_SHOW, false) ? "开启" : "关闭");

        //takagen99 : Set HomeApi as default
        View initFocus = findViewById(initialFocusId);
        if (initFocus != null) initFocus.requestFocus();

        setClick(R.id.llDebug, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                Hawk.put(HawkConfig.DEBUG_OPEN, !Hawk.get(HawkConfig.DEBUG_OPEN, false));
                setTxt(tvDebugOpen, Hawk.get(HawkConfig.DEBUG_OPEN, false) ? "开启" : "关闭");
            }
        });
        // Input Source URL ------------------------------------------------------------------------
        setClick(R.id.llApi, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                ApiDialog dialog = new ApiDialog(mActivity);
                dialog.setOnListener(new ApiDialog.OnListener() {
                    @Override
                    public void onchange(String api) {
                        Hawk.put(HawkConfig.API_URL, api);
                        MoreSourceManager.addOrUpdate(null, api, true);
                        setTxt(tvApi, api);
                        refreshMoreSourceText();
                    }
                });
                dialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
                    @Override
                    public void onDismiss(DialogInterface dialog) {
                        ((BaseActivity) mActivity).hideSystemUI(true);
                    }
                });
                dialog.show();
            }
        });
        setClick(R.id.llApiHistory, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ArrayList<String> history = Hawk.get(HawkConfig.API_HISTORY, new ArrayList<String>());
                if (history.isEmpty())
                    return;
                String current = Hawk.get(HawkConfig.API_URL, "");
                int idx = 0;
                if (history.contains(current))
                    idx = history.indexOf(current);
                ApiHistoryDialog dialog = new ApiHistoryDialog(getContext());
                dialog.setTip(getString(R.string.dia_history_list));
                dialog.setAdapter(new ApiHistoryDialogAdapter.SelectDialogInterface() {
                    @Override
                    public void click(String api) {
                        MoreSourceManager.switchTo(api);
                        Hawk.put(HawkConfig.API_URL, api);
                        setTxt(tvApi, api);
                        refreshMoreSourceText();
                        dialog.dismiss();
                    }

                    @Override
                    public void del(String value, ArrayList<String> data) {
                        Hawk.put(HawkConfig.API_HISTORY, data);
                    }
                }, history, idx);
                dialog.show();
            }
        });
        // 1. HOME Configuration ---------------------------------------------------------------- //
        // Select Home Source ------------------------------------
        setClick(R.id.llHomeApi, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                List<SourceBean> sites = new ArrayList<>();
                for (SourceBean sb : ApiConfig.get().getSourceBeanList()) {
                    if (sb.getHide() == 0) sites.add(sb);
                }
                if (sites.size() > 0) {
                    SelectDialog<SourceBean> dialog = new SelectDialog<>(mActivity);

                    // Multi Column Selection
                    int spanCount = (int) Math.floor(sites.size() / 10);
                    if (spanCount <= 1) spanCount = 1;
                    if (spanCount >= 3) spanCount = 3;

                    TvRecyclerView tvRecyclerView = dialog.findViewById(R.id.list);
                    tvRecyclerView.setLayoutManager(new V7GridLayoutManager(dialog.getContext(), spanCount));
                    ConstraintLayout cl_root = dialog.findViewById(R.id.cl_root);
                    ViewGroup.LayoutParams clp = cl_root.getLayoutParams();
                    if (spanCount != 1) {
                        clp.width = AutoSizeUtils.mm2px(dialog.getContext(), 400 + 260 * (spanCount - 1));
                    }

                    dialog.setTip(getString(R.string.dia_source));
                    dialog.setAdapter(tvRecyclerView, new SelectDialogAdapter.SelectDialogInterface<SourceBean>() {
                        @Override
                        public void click(SourceBean value, int pos) {
                            ApiConfig.get().setSourceBean(value);
                            setTxt(tvHomeApi, ApiConfig.get().getHomeSourceBean().getName());
                        }

                        @Override
                        public String getDisplay(SourceBean val) {
                            return val.getName();
                        }
                    }, new DiffUtil.ItemCallback<SourceBean>() {
                        @Override
                        public boolean areItemsTheSame(@NonNull @NotNull SourceBean oldItem, @NonNull @NotNull SourceBean newItem) {
                            return oldItem == newItem;
                        }

                        @Override
                        public boolean areContentsTheSame(@NonNull @NotNull SourceBean oldItem, @NonNull @NotNull SourceBean newItem) {
                            return oldItem.getKey().equals(newItem.getKey());
                        }
                    }, sites, sites.indexOf(ApiConfig.get().getHomeSourceBean()));
                    dialog.show();
                }
            }
        });
        // Switch to show / hide source header --------------------------
        setClick(R.id.llHomeShow, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                Hawk.put(HawkConfig.HOME_SHOW_SOURCE, !Hawk.get(HawkConfig.HOME_SHOW_SOURCE, false));
                setTxt(tvHomeShow, Hawk.get(HawkConfig.HOME_SHOW_SOURCE, true) ? "开启" : "关闭");
            }
        });
        setClick(R.id.llHomeIcon, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                HomeIconDialog dialog = new HomeIconDialog(mActivity);
                dialog.show();
            }
        });
        // Select Home Display Type : Douban / Recommended / History -----
        setClick(R.id.llHomeRec, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                int defaultPos = Hawk.get(HawkConfig.HOME_REC, 0);
                ArrayList<Integer> types = new ArrayList<>();
                types.add(0);
                types.add(1);
                types.add(2);
                SelectDialog<Integer> dialog = new SelectDialog<>(mActivity);
                dialog.setTip(getString(R.string.dia_hm_type));
                dialog.setAdapter(null, new SelectDialogAdapter.SelectDialogInterface<Integer>() {
                    @Override
                    public void click(Integer value, int pos) {
                        Hawk.put(HawkConfig.HOME_REC, value);
                        setTxt(tvHomeRec, getHomeRecName(value));
                    }

                    @Override
                    public String getDisplay(Integer val) {
                        return getHomeRecName(val);
                    }
                }, new DiffUtil.ItemCallback<Integer>() {
                    @Override
                    public boolean areItemsTheSame(@NonNull @NotNull Integer oldItem, @NonNull @NotNull Integer newItem) {
                        return oldItem.intValue() == newItem.intValue();
                    }

                    @Override
                    public boolean areContentsTheSame(@NonNull @NotNull Integer oldItem, @NonNull @NotNull Integer newItem) {
                        return oldItem.intValue() == newItem.intValue();
                    }
                }, types, defaultPos);
                dialog.show();
            }
        });
        // History to Keep ------------------------------------------
        setClick(R.id.llHomeNum, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                int defaultPos = Hawk.get(HawkConfig.HOME_NUM, 0);
                ArrayList<Integer> types = new ArrayList<>();
                types.add(0);
                types.add(1);
                types.add(2);
                types.add(3);
                types.add(4);
                SelectDialog<Integer> dialog = new SelectDialog<>(mActivity);
                dialog.setTip(getString(R.string.dia_history));
                dialog.setAdapter(null, new SelectDialogAdapter.SelectDialogInterface<Integer>() {
                    @Override
                    public void click(Integer value, int pos) {
                        Hawk.put(HawkConfig.HOME_NUM, value);
                        setTxt(tvHomeNum, HistoryHelper.getHomeRecName(value));
                    }

                    @Override
                    public String getDisplay(Integer val) {
                        return HistoryHelper.getHomeRecName(val);
                    }
                }, new DiffUtil.ItemCallback<Integer>() {
                    @Override
                    public boolean areItemsTheSame(@NonNull @NotNull Integer oldItem, @NonNull @NotNull Integer newItem) {
                        return oldItem.intValue() == newItem.intValue();
                    }

                    @Override
                    public boolean areContentsTheSame(@NonNull @NotNull Integer oldItem, @NonNull @NotNull Integer newItem) {
                        return oldItem.intValue() == newItem.intValue();
                    }
                }, types, defaultPos);
                dialog.show();
            }
        });
        // 2. PLAYER Configuration -------------------------------------------------------------- //
        // Switch for Preview Window -------------------------------
        setClick(R.id.showPreview, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                Hawk.put(HawkConfig.SHOW_PREVIEW, !Hawk.get(HawkConfig.SHOW_PREVIEW, true));
                setTxt(tvShowPreviewText, Hawk.get(HawkConfig.SHOW_PREVIEW, true) ? "开启" : "关闭");
            }
        });
        // Switch for Auto Change Parse/Line/Site ------------------
        setClick(R.id.llAutoChange, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                Hawk.put(HawkConfig.AUTO_CHANGE_SOURCE, !Hawk.get(HawkConfig.AUTO_CHANGE_SOURCE, true));
                setTxt(tvAutoChangeText, Hawk.get(HawkConfig.AUTO_CHANGE_SOURCE, true) ? "开启" : "关闭");
            }
        });
        // Switch for resolved URL cache --------------------------
        setClick(R.id.llPlayCache, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                Hawk.put(HawkConfig.PLAY_URL_CACHE, !Hawk.get(HawkConfig.PLAY_URL_CACHE, true));
                setTxt(tvPlayCacheText, Hawk.get(HawkConfig.PLAY_URL_CACHE, true) ? "开启" : "关闭");
                if (!Hawk.get(HawkConfig.PLAY_URL_CACHE, true)) {
                    AutoChangeManager.get().clearAllCache();
                }
            }
        });
        // Multi repository management ------------------------------
        setClick(R.id.llMoreSource, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                showMoreSourceDialog();
            }
        });
        // Select Screen Ratio -------------------------------------
        setClick(R.id.llScale, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                int defaultPos = Hawk.get(HawkConfig.PLAY_SCALE, 0);
                ArrayList<Integer> players = new ArrayList<>();
                players.add(0);
                players.add(1);
                players.add(2);
                players.add(3);
                players.add(4);
                players.add(5);
                SelectDialog<Integer> dialog = new SelectDialog<>(mActivity);
                dialog.setTip(getString(R.string.dia_ratio));
                dialog.setAdapter(null, new SelectDialogAdapter.SelectDialogInterface<Integer>() {
                    @Override
                    public void click(Integer value, int pos) {
                        Hawk.put(HawkConfig.PLAY_SCALE, value);
                        setTxt(tvScale, PlayerHelper.getScaleName(value));
                    }

                    @Override
                    public String getDisplay(Integer val) {
                        return PlayerHelper.getScaleName(val);
                    }
                }, new DiffUtil.ItemCallback<Integer>() {
                    @Override
                    public boolean areItemsTheSame(@NonNull @NotNull Integer oldItem, @NonNull @NotNull Integer newItem) {
                        return oldItem.intValue() == newItem.intValue();
                    }

                    @Override
                    public boolean areContentsTheSame(@NonNull @NotNull Integer oldItem, @NonNull @NotNull Integer newItem) {
                        return oldItem.intValue() == newItem.intValue();
                    }
                }, players, defaultPos);
                dialog.show();
            }
        });
        //后台播放
        Integer defaultBgPlayTypePos = Hawk.get(HawkConfig.BACKGROUND_PLAY_TYPE, 0);
        ArrayList<String> bgPlayTypes = new ArrayList<>();
        bgPlayTypes.add("关闭");
        bgPlayTypes.add("开启");
        bgPlayTypes.add("画中画");
        if (defaultBgPlayTypePos == null || defaultBgPlayTypePos < 0 || defaultBgPlayTypePos >= bgPlayTypes.size()) {
            defaultBgPlayTypePos = 0;
        }
        setTxt(R.id.tvBackgroundPlayType, bgPlayTypes.get(defaultBgPlayTypePos));
        setClick(R.id.llBackgroundPlay, view -> {
            FastClickCheckUtil.check(view);
            int bgPlayTypePos = Hawk.get(HawkConfig.BACKGROUND_PLAY_TYPE, 0);
            SelectDialog<String> dialog = new SelectDialog<>(mActivity);
            dialog.setTip("请选择");
            dialog.setAdapter(null, new SelectDialogAdapter.SelectDialogInterface<String>() {
                @Override
                public void click(String value, int pos) {
                    setTxt(R.id.tvBackgroundPlayType, value);
                    Hawk.put(HawkConfig.BACKGROUND_PLAY_TYPE, pos);
                }
                @Override
                public String getDisplay(String val) {
                    return val;
                }
            }, new DiffUtil.ItemCallback<String>() {
                @Override
                public boolean areItemsTheSame(@NonNull @NotNull String oldItem, @NonNull @NotNull String newItem) {
                    return oldItem.equals(newItem);
                }
                @Override
                public boolean areContentsTheSame(@NonNull @NotNull String oldItem, @NonNull @NotNull String newItem) {
                    return oldItem.equals(newItem);
                }
            }, bgPlayTypes,bgPlayTypePos);
            dialog.show();
        });
        // Select PLAYER Type --------------------------------------------
        setClick(R.id.llPlay, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                int defaultPos = Hawk.get(HawkConfig.PLAY_TYPE, 0);
                ArrayList<Integer> players = new ArrayList<>();
                players.add(0);
                players.add(1);
                players.add(2);
                players.add(3);
                if (MXPlayer.getPackageInfo()!=null){
                    players.add(10);
                }
                if (ReexPlayer.getPackageInfo() != null){
                    players.add(11);
                }
                if (Kodi.getPackageInfo() != null){
                    players.add(12);
                }
                SelectDialog<Integer> dialog = new SelectDialog<>(mActivity);
                dialog.setTip(getString(R.string.dia_player));
                dialog.setAdapter(null, new SelectDialogAdapter.SelectDialogInterface<Integer>() {
                    @Override
                    public void click(Integer value, int pos) {
                        Hawk.put(HawkConfig.PLAY_TYPE, value);
                        setTxt(tvPlay, PlayerHelper.getPlayerName(value));
                        PlayerHelper.init();
                    }

                    @Override
                    public String getDisplay(Integer val) {
                        return PlayerHelper.getPlayerName(val);
                    }
                }, new DiffUtil.ItemCallback<Integer>() {
                    @Override
                    public boolean areItemsTheSame(@NonNull @NotNull Integer oldItem, @NonNull @NotNull Integer newItem) {
                        return oldItem.intValue() == newItem.intValue();
                    }

                    @Override
                    public boolean areContentsTheSame(@NonNull @NotNull Integer oldItem, @NonNull @NotNull Integer newItem) {
                        return oldItem.intValue() == newItem.intValue();
                    }
                }, players, defaultPos);
                dialog.show();
            }
        });


        // Select DECODER Type --------------------------------------------
        //更改选择是否用硬解码还是软解码 改成播放器设置
        setClick(R.id.llMediaSetting, view -> {
            FastClickCheckUtil.check(view);
            MediaSettingDialog mediaSettingDialog = new MediaSettingDialog(view.getContext());
            mediaSettingDialog.setOnDismissListener(d -> setTxt(R.id.tvMediaCodec, getMediaCodecSummary()));
            mediaSettingDialog.show();
        });

        // toggle purify video -------------------------------------
        setClick(R.id.llVideoPurify, v -> {
            FastClickCheckUtil.check(v);
            Hawk.put(HawkConfig.VIDEO_PURIFY, !Hawk.get(HawkConfig.VIDEO_PURIFY, true));
            setTxt(tvVideoPurifyText, Hawk.get(HawkConfig.VIDEO_PURIFY, true) ? "开启" : "关闭");
        });

        // 3. SYSTEM Configuration -------------------------------------------------------------- //
        // Select Webview ---------------------------------------------
        setClick(R.id.llParseWebVew, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                boolean useSystem = !Hawk.get(HawkConfig.PARSE_WEBVIEW, true);
                Hawk.put(HawkConfig.PARSE_WEBVIEW, useSystem);
                setTxt(tvParseWebView, Hawk.get(HawkConfig.PARSE_WEBVIEW, true) ? "系统自带" : "XWalkView");
                if (!useSystem) {
                    Toast.makeText(mContext, "注意: XWalkView只适用于部分低Android版本，Android5.0以上推荐使用系统自带", Toast.LENGTH_LONG).show();
                    XWalkInitDialog dialog = new XWalkInitDialog(mContext);
                    dialog.setOnListener(new XWalkInitDialog.OnListener() {
                        @Override
                        public void onchange() {
                        }
                    });
                    dialog.show();
                }
            }
        });
        // Select System Render ( Surface/Texture View ) ---------------------
        setClick(R.id.llRender, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                int defaultPos = Hawk.get(HawkConfig.PLAY_RENDER, 0);
                ArrayList<Integer> renders = new ArrayList<>();
                renders.add(0);
                renders.add(1);
                SelectDialog<Integer> dialog = new SelectDialog<>(mActivity);
                dialog.setTip(getString(R.string.dia_render));
                dialog.setAdapter(null, new SelectDialogAdapter.SelectDialogInterface<Integer>() {
                    @Override
                    public void click(Integer value, int pos) {
                        Hawk.put(HawkConfig.PLAY_RENDER, value);
                        setTxt(tvRender, PlayerHelper.getRenderName(value));
                        PlayerHelper.init();
                    }

                    @Override
                    public String getDisplay(Integer val) {
                        return PlayerHelper.getRenderName(val);
                    }
                }, new DiffUtil.ItemCallback<Integer>() {
                    @Override
                    public boolean areItemsTheSame(@NonNull @NotNull Integer oldItem, @NonNull @NotNull Integer newItem) {
                        return oldItem.intValue() == newItem.intValue();
                    }

                    @Override
                    public boolean areContentsTheSame(@NonNull @NotNull Integer oldItem, @NonNull @NotNull Integer newItem) {
                        return oldItem.intValue() == newItem.intValue();
                    }
                }, renders, defaultPos);
                dialog.show();
            }
        });
        // Select DNS ---------------------------------------------
        setClick(R.id.llDns, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                int dohUrl = Hawk.get(HawkConfig.DOH_URL, 0);

                SelectDialog<String> dialog = new SelectDialog<>(mActivity);
                dialog.setTip(getString(R.string.dia_dns));
                dialog.setAdapter(null, new SelectDialogAdapter.SelectDialogInterface<String>() {
                    @Override
                    public void click(String value, int pos) {
                        setTxt(tvDns, OkGoHelper.dnsHttpsList.get(pos));
                        Hawk.put(HawkConfig.DOH_URL, pos);
                        String url = OkGoHelper.getDohUrl(pos);
                        OkGoHelper.applyDoh(pos);
                        IjkMediaPlayer.toggleDotPort(pos > 0);
                    }

                    @Override
                    public String getDisplay(String val) {
                        return val;
                    }
                }, new DiffUtil.ItemCallback<String>() {
                    @Override
                    public boolean areItemsTheSame(@NonNull @NotNull String oldItem, @NonNull @NotNull String newItem) {
                        return oldItem.equals(newItem);
                    }

                    @Override
                    public boolean areContentsTheSame(@NonNull @NotNull String oldItem, @NonNull @NotNull String newItem) {
                        return oldItem.equals(newItem);
                    }
                }, OkGoHelper.dnsHttpsList, dohUrl);
                dialog.show();
            }
        });
        // Select Backup / Restore -------------------------------------
        setClick(R.id.llBackup, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                BackupDialog dialog = new BackupDialog(mActivity);
                dialog.show();
            }
        });
        // resetApp
        setClick(R.id.llReset, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                ResetDialog dialog = new ResetDialog(mActivity);
                dialog.show();
            }
        });
        // Load Wallpaper from URL -------------------------------------
        setClick(R.id.llWp, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                String wpUrl = ApiConfig.get().wallpaper;
                if (wpUrl == null || wpUrl.trim().isEmpty()) {
                    Toast.makeText(mContext, "当前配置源未提供壁纸地址", Toast.LENGTH_SHORT).show();
                    return;
                }
                Toast.makeText(mContext, getString(R.string.mn_wall_load), Toast.LENGTH_SHORT).show();
                OkGo.<File>get(wpUrl).execute(new FileCallback(requireActivity().getFilesDir().getAbsolutePath(), "wp") {
                    @Override
                    public void onSuccess(Response<File> response) {
                        ((BaseActivity) requireActivity()).changeWallpaper(true);
                    }

                    @Override
                    public void onError(Response<File> response) {
                        super.onError(response);
                    }

                    @Override
                    public void downloadProgress(Progress progress) {
                        super.downloadProgress(progress);
                    }
                });
            }
        });
        // Restore Default Wallpaper from system -------------------------
        setClick(R.id.llWpRecovery, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                File wp = new File(requireActivity().getFilesDir().getAbsolutePath() + "/wp");
                if (wp.exists())
                    wp.delete();
                ((BaseActivity) requireActivity()).changeWallpaper(true);
            }
        });
        // Select Search Display Results ( Text or Picture ) -------------
        setClick(R.id.llSearchView, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                int defaultPos = Hawk.get(HawkConfig.SEARCH_VIEW, 0);
                ArrayList<Integer> types = new ArrayList<>();
                types.add(0);
                types.add(1);
                SelectDialog<Integer> dialog = new SelectDialog<>(mActivity);
                dialog.setTip(getString(R.string.dia_search));
                dialog.setAdapter(null, new SelectDialogAdapter.SelectDialogInterface<Integer>() {
                    @Override
                    public void click(Integer value, int pos) {
                        Hawk.put(HawkConfig.SEARCH_VIEW, value);
                        setTxt(tvSearchView, getSearchView(value));
                    }

                    @Override
                    public String getDisplay(Integer val) {
                        return getSearchView(val);
                    }
                }, new DiffUtil.ItemCallback<Integer>() {
                    @Override
                    public boolean areItemsTheSame(@NonNull @NotNull Integer oldItem, @NonNull @NotNull Integer newItem) {
                        return oldItem.intValue() == newItem.intValue();
                    }

                    @Override
                    public boolean areContentsTheSame(@NonNull @NotNull Integer oldItem, @NonNull @NotNull Integer newItem) {
                        return oldItem.intValue() == newItem.intValue();
                    }
                }, types, defaultPos);
                dialog.show();
            }
        });
        setClick(R.id.showFastSearch, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                Hawk.put(HawkConfig.FAST_SEARCH_MODE, !Hawk.get(HawkConfig.FAST_SEARCH_MODE, false));
                setTxt(tvFastSearchText, Hawk.get(HawkConfig.FAST_SEARCH_MODE, false) ? "开启" : "关闭");
            }
        });
        // Select App Language ( English / Chinese ) -----------------
        setClick(R.id.llLocale, new View.OnClickListener() {
            private final int chkLang = Hawk.get(HawkConfig.HOME_LOCALE, 0);

            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                int defaultPos = Hawk.get(HawkConfig.HOME_LOCALE, 0);
                ArrayList<Integer> types = new ArrayList<>();
                types.add(0);
                types.add(1);
                SelectDialog<Integer> dialog = new SelectDialog<>(mActivity);
                dialog.setTip(getString(R.string.dia_locale));
                dialog.setAdapter(null, new SelectDialogAdapter.SelectDialogInterface<Integer>() {
                    @Override
                    public void click(Integer value, int pos) {
                        Hawk.put(HawkConfig.HOME_LOCALE, value);
                        setTxt(tvLocale, getLocaleView(value));
                    }

                    @Override
                    public String getDisplay(Integer val) {
                        return getLocaleView(val);
                    }
                }, new DiffUtil.ItemCallback<Integer>() {
                    @Override
                    public boolean areItemsTheSame(@NonNull @NotNull Integer oldItem, @NonNull @NotNull Integer newItem) {
                        return oldItem.intValue() == newItem.intValue();
                    }

                    @Override
                    public boolean areContentsTheSame(@NonNull @NotNull Integer oldItem, @NonNull @NotNull Integer newItem) {
                        return oldItem.intValue() == newItem.intValue();
                    }
                }, types, defaultPos);
                dialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
                    @Override
                    public void onDismiss(DialogInterface dialog) {
                        if (chkLang != Hawk.get(HawkConfig.HOME_LOCALE, 0)) {
                            reloadActivity();
                        }
                    }
                });
                dialog.show();
            }
        });
        // Select App Theme Color -------------------------------------
        setClick(R.id.llTheme, new View.OnClickListener() {
            private final int chkTheme = Hawk.get(HawkConfig.THEME_SELECT, 0);

            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                int defaultPos = Hawk.get(HawkConfig.THEME_SELECT, 0);
                ArrayList<Integer> types = new ArrayList<>();
                types.add(0);
                types.add(1);
                types.add(2);
                types.add(3);
                types.add(4);
                types.add(5);
                types.add(6);
                SelectDialog<Integer> dialog = new SelectDialog<>(mActivity);
                dialog.setTip(getString(R.string.dia_theme));
                dialog.setAdapter(null, new SelectDialogAdapter.SelectDialogInterface<Integer>() {
                    @Override
                    public void click(Integer value, int pos) {
                        Hawk.put(HawkConfig.THEME_SELECT, value);
                        setTxt(tvTheme, getThemeView(value));
                    }

                    @Override
                    public String getDisplay(Integer val) {
                        return getThemeView(val);
                    }
                }, new DiffUtil.ItemCallback<Integer>() {
                    @Override
                    public boolean areItemsTheSame(@NonNull @NotNull Integer oldItem, @NonNull @NotNull Integer newItem) {
                        return oldItem.intValue() == newItem.intValue();
                    }

                    @Override
                    public boolean areContentsTheSame(@NonNull @NotNull Integer oldItem, @NonNull @NotNull Integer newItem) {
                        return oldItem.intValue() == newItem.intValue();
                    }
                }, types, defaultPos);
                dialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
                    @Override
                    public void onDismiss(DialogInterface dialog) {
                        if (chkTheme != Hawk.get(HawkConfig.THEME_SELECT, 0)) {
                            reloadActivity();
                        }
                    }
                });
                dialog.show();
            }
        });
        // About App -----------------------------------------------
        setClick(R.id.llAbout, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                AboutDialog dialog = new AboutDialog(mActivity);
                dialog.show();
            }
        });

        setClick(R.id.llHomeLive, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                Hawk.put(HawkConfig.HOME_DEFAULT_SHOW, !Hawk.get(HawkConfig.HOME_DEFAULT_SHOW, false));
                setTxt(tvHomeDefaultShow, Hawk.get(HawkConfig.HOME_DEFAULT_SHOW, true) ? "开启" : "关闭");
            }
        });



    }


    @Override
    public void onResume() {
        super.onResume();
        if (rootView != null) refreshSettingTexts();
    }

    protected void refreshSettingTexts() {
        setTxt(tvFastSearchText, Hawk.get(HawkConfig.FAST_SEARCH_MODE, false) ? "开启" : "关闭");
        setTxt(tvDebugOpen, Hawk.get(HawkConfig.DEBUG_OPEN, false) ? "开启" : "关闭");
        setTxt(tvApi, Hawk.get(HawkConfig.API_URL, ""));
        SourceBean homeSource = ApiConfig.get().getHomeSourceBean();
        setTxt(tvHomeApi, homeSource == null ? "" : homeSource.getName());
        setTxt(tvHomeShow, Hawk.get(HawkConfig.HOME_SHOW_SOURCE, false) ? "开启" : "关闭");
        setTxt(tvHomeRec, getHomeRecName(Hawk.get(HawkConfig.HOME_REC, 0)));
        setTxt(tvHomeNum, HistoryHelper.getHomeRecName(Hawk.get(HawkConfig.HOME_NUM, 0)));
        setTxt(tvShowPreviewText, Hawk.get(HawkConfig.SHOW_PREVIEW, true) ? "开启" : "关闭");
        setTxt(tvScale, PlayerHelper.getScaleName(Hawk.get(HawkConfig.PLAY_SCALE, 0)));
        setTxt(tvPlay, PlayerHelper.getPlayerName(Hawk.get(HawkConfig.PLAY_TYPE, 0)));
        setTxt(tvVideoPurifyText, Hawk.get(HawkConfig.VIDEO_PURIFY, true) ? "开启" : "关闭");
        setTxt(tvAutoChangeText, Hawk.get(HawkConfig.AUTO_CHANGE_SOURCE, true) ? "开启" : "关闭");
        setTxt(tvPlayCacheText, Hawk.get(HawkConfig.PLAY_URL_CACHE, true) ? "开启" : "关闭");
        refreshMoreSourceText();
        setTxt(tvLocale, getLocaleView(Hawk.get(HawkConfig.HOME_LOCALE, 0)));
        setTxt(tvTheme, getThemeView(Hawk.get(HawkConfig.THEME_SELECT, 0)));
        setTxt(tvRender, PlayerHelper.getRenderName(Hawk.get(HawkConfig.PLAY_RENDER, 0)));
        setTxt(tvParseWebView, Hawk.get(HawkConfig.PARSE_WEBVIEW, true) ? "系统自带" : "XWalkView");
        setTxt(tvSearchView, getSearchView(Hawk.get(HawkConfig.SEARCH_VIEW, 0)));
        setTxt(tvDns, getDohName());
        setTxt(tvHomeDefaultShow, Hawk.get(HawkConfig.HOME_DEFAULT_SHOW, false) ? "开启" : "关闭");
        setTxt(R.id.tvBackgroundPlayType, getBgPlayTypeName(Hawk.get(HawkConfig.BACKGROUND_PLAY_TYPE, 0)));
        setTxt(R.id.tvMediaCodec, getMediaCodecSummary());
    }

    private String getBgPlayTypeName(int pos) {
        String[] arr = {"关闭", "开启", "画中画"};
        return (pos >= 0 && pos < arr.length) ? arr[pos] : arr[0];
    }

    private String getDohName() {
        int pos = Hawk.get(HawkConfig.DOH_URL, 0);
        if (pos < 0 || pos >= OkGoHelper.dnsHttpsList.size()) pos = 0;
        return OkGoHelper.dnsHttpsList.get(pos);
    }

    private String getMediaCodecSummary() {
        String codec = HawkUtils.getIJKCodec();
        return (codec == null || codec.isEmpty()) ? "解码与缓存参数" : codec;
    }

    String getHomeRecName(int type) {
        if (type == 1) {
            return "站点推荐";
        } else if (type == 2) {
            return "观看历史";
        } else {
            return "豆瓣热播";
        }
    }

    String getSearchView(int type) {
        if (type == 0) {
            return "文字列表";
        } else {
            return "缩略图";
        }
    }

    String getLocaleView(int type) {
        if (type == 0) {
            return "中文";
        } else {
            return "英文";
        }
    }

    String getThemeView(int type) {
        if (type == 0) {
            return "奈飞";
        } else if (type == 1) {
            return "哆啦";
        } else if (type == 2) {
            return "百事";
        } else if (type == 3) {
            return "鸣人";
        } else if (type == 4) {
            return "小黄";
        } else if (type == 5) {
            return "八神";
        } else {
            return "樱花";
        }
    }

    void reloadActivity() {
        Intent intent = getActivity().getApplicationContext().getPackageManager().getLaunchIntentForPackage(getActivity().getApplication().getPackageName());
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        Bundle bundle = new Bundle();
        bundle.putBoolean("useCache", true);
        intent.putExtras(bundle);
        getActivity().getApplicationContext().startActivity(intent);
        //  android.os.Process.killProcess(android.os.Process.myPid());
        //  System.exit(0);
    }


    private void refreshMoreSourceText() {
        if (tvMoreSource == null) return;
        ArrayList<MoreSourceBean> list = MoreSourceManager.getList();
        setTxt(tvMoreSource, list.size() + " 个仓库");
    }

    private void showMoreSourceDialog() {
        final ArrayList<MoreSourceBean> list = MoreSourceManager.getList();
        final ArrayList<String> labels = new ArrayList<>();
        int idx = 0;
        for (int i = 0; i < list.size(); i++) {
            labels.add(MoreSourceManager.label(list.get(i)));
            if (list.get(i).isSelected()) idx = i;
        }
        if (labels.isEmpty()) {
            Toast.makeText(mActivity, "请先在源地址中添加仓库", Toast.LENGTH_SHORT).show();
            return;
        }
        ApiHistoryDialog dialog = new ApiHistoryDialog(mActivity);
        dialog.setTip("仓库管理（点击切换 / 删除按钮移除）");
        dialog.setAdapter(new ApiHistoryDialogAdapter.SelectDialogInterface() {
            @Override
            public void click(String value) {
                String url = MoreSourceManager.urlFromLabel(value);
                MoreSourceManager.switchTo(url);
                setTxt(tvApi, url);
                refreshMoreSourceText();
                dialog.dismiss();
                Toast.makeText(mActivity, "已切换仓库，正在重新加载", Toast.LENGTH_SHORT).show();
                HomeActivity.reHome(mActivity);
            }

            @Override
            public void del(String value, ArrayList<String> data) {
                String url = MoreSourceManager.urlFromLabel(value);
                boolean wasCur = MoreSourceManager.norm(String.valueOf(Hawk.get(HawkConfig.API_URL, ""))).equals(url);
                MoreSourceManager.remove(url);
                String now = String.valueOf(Hawk.get(HawkConfig.API_URL, ""));
                setTxt(tvApi, now);
                refreshMoreSourceText();
                if (wasCur && !now.isEmpty()) {
                    Toast.makeText(mActivity, "已切换到其他仓库，正在重新加载", Toast.LENGTH_SHORT).show();
                    HomeActivity.reHome(mActivity);
                }
            }
        }, labels, idx);
        dialog.show();
    }
}
