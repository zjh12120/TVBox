package com.github.tvbox.osc.ui.activity;

import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.os.Bundle;
import android.view.View;
import android.view.animation.BounceInterpolator;// 添加选中放大效果
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.RecyclerView;

import com.chad.library.adapter.base.BaseQuickAdapter;
import com.github.catvod.crawler.JsLoader;
import com.github.tvbox.osc.R;
import com.github.tvbox.osc.api.ApiConfig;
import com.github.tvbox.osc.base.BaseActivity;
import com.github.tvbox.osc.bean.AbsXml;
import com.github.tvbox.osc.bean.Movie;
import com.github.tvbox.osc.bean.SourceBean;
import com.github.tvbox.osc.event.RefreshEvent;
import com.github.tvbox.osc.event.ServerEvent;
import com.github.tvbox.osc.ui.adapter.FastListAdapter;
import com.github.tvbox.osc.ui.adapter.FastSearchAdapter;
import com.github.tvbox.osc.ui.adapter.SearchWordAdapter;
import com.github.tvbox.osc.util.FastClickCheckUtil;
import com.github.tvbox.osc.util.HawkConfig;
import com.orhanobut.hawk.Hawk;
import com.github.tvbox.osc.util.PlayStatsManager;
import com.github.tvbox.osc.util.ProbeDotHelper;
import com.github.tvbox.osc.util.SearchHelper;
import com.github.tvbox.osc.util.SearchResultStore;
import com.github.tvbox.osc.util.SourceProbeManager;
import com.github.tvbox.osc.viewmodel.SourceViewModel;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.lzy.okgo.OkGo;
import com.lzy.okgo.callback.AbsCallback;
import com.lzy.okgo.model.Response;
import com.owen.tvrecyclerview.widget.TvRecyclerView;
import com.owen.tvrecyclerview.widget.V7GridLayoutManager;
import com.owen.tvrecyclerview.widget.V7LinearLayoutManager;

import org.greenrobot.eventbus.EventBus;
import org.greenrobot.eventbus.Subscribe;
import org.greenrobot.eventbus.ThreadMode;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * @author pj567
 * @date :2020/12/23
 * @description:
 */
public class FastSearchActivity extends BaseActivity {
    private LinearLayout llLayout;
    private TextView mSearchTitle;
    private TvRecyclerView mGridView;
    private TvRecyclerView mGridViewFilter;
    private TvRecyclerView mGridViewWord;
    private TvRecyclerView mGridViewWordFenci;
    SourceViewModel sourceViewModel;

    private SearchWordAdapter searchWordAdapter;
    private FastSearchAdapter searchAdapter;
    private FastSearchAdapter searchAdapterFilter;
    private FastListAdapter spListAdapter;
    private String searchTitle = "";
    public static volatile boolean pendingAutoPlay = false;
    private boolean autoPlayOnFinish = false;
    private HashMap<String, String> spNames;
    private boolean isFilterMode = false;
    private String searchFilterKey = "";    // 过滤的key
    private HashMap<String, ArrayList<Movie.Video>> resultVods; // 搜索结果
    private int finishedCount = 0;
    private final List<String> quickSearchWord = new ArrayList<>();
    private HashMap<String, String> mCheckSources = null;

    // ---- candidate pre-probe state dots (gray loading / green ok / red fail) ----
    // State updates are pushed straight to the few visible dots; the adapter is
    // never rebound while probing, so cards do not flicker.
    private boolean probeListenerBound = false;
    private final SourceProbeManager.Listener probeListener = new SourceProbeManager.Listener() {
        @Override
        public void onProbeStatesChanged(List<Movie.Video> changed) {
            try {
                if (searchAdapter != null) {
                    ProbeDotHelper.applyChanged(mGridView, searchAdapter.getData(), changed);
                }
                if (searchAdapterFilter != null) {
                    ProbeDotHelper.applyChanged(mGridViewFilter, searchAdapterFilter.getData(), changed);
                }
            } catch (Throwable ignored) {
            }
        }
    };

    private final View.OnFocusChangeListener focusChangeListener = new View.OnFocusChangeListener() {
        @Override
        public void onFocusChange(View itemView, boolean hasFocus) {
            try {
                if (!hasFocus) {
                    spListAdapter.onLostFocus(itemView);
                } else {
                    int ret = spListAdapter.onSetFocus(itemView);
                    if (ret < 0) return;
                    TextView v = (TextView) itemView;
                    String sb = v.getText().toString();
                    filterResult(sb);
                }
            } catch (Exception e) {
                Toast.makeText(FastSearchActivity.this, e.toString(), Toast.LENGTH_SHORT).show();
            }
        }
    };

    @Override
    protected int getLayoutResID() {
        return R.layout.activity_fast_search;
    }

    @Override
    protected void init() {
        spNames = new HashMap<String, String>();
        resultVods = new HashMap<String, ArrayList<Movie.Video>>();
        initView();
        initViewModel();
        initData();
    }

    private volatile boolean searchRunning = false;
    private volatile boolean searchFinished = false;
    private volatile boolean uiActive = false;
    // Remember the card position the user last focused in each grid so that
    // coming back from DetailActivity lands on the same card instead of
    // letting Android fall back to the first focusable (the empty word bar).
    private int lastGridPos = 0;
    private int lastFilterPos = 0;

    @Override
    protected void onStart() {
        super.onStart();
        uiActive = true;
        // Re-take ownership when coming back from detail/another search page.
        SourceProbeManager.get().attach(this, probeListener);
        if (!searchRunning) {
            SourceProbeManager.get().pauseFor(this, false);
            probeVisibleCards();
        }
        ensureFocusRestored();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) ensureFocusRestored();
    }

    /**
     * If nothing visible owns the focus (typical after returning from the
     * detail page, where the grid child lost focus and Android auto-focused
     * the empty segmentation bar), put focus back on the last focused card.
     */
    private void ensureFocusRestored() {
        try {
            getWindow().getDecorView().post(new Runnable() {
                @Override
                public void run() {
                    try {
                        if (isFinishing() || isDestroyed()) return;
                        View cur = getCurrentFocus();
                        if (cur != null && (isDescendantOf(cur, mGridView)
                                || isDescendantOf(cur, mGridViewFilter)
                                || isDescendantOf(cur, mGridViewWord)
                                || (mGridViewWordFenci.getVisibility() == View.VISIBLE
                                && isDescendantOf(cur, mGridViewWordFenci)))) {
                            return;
                        }
                        if (isFilterMode && focusGridChild(mGridViewFilter, lastFilterPos)) return;
                        if (focusGridChild(mGridView, lastGridPos)) return;
                        if (mGridViewWord.getChildCount() > 0) {
                            View first = mGridViewWord.getChildAt(0);
                            if (first != null) first.requestFocus();
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
        } catch (Throwable ignored) {
        }
    }

    private static boolean isDescendantOf(View v, View parent) {
        View cur = v;
        while (cur != null) {
            if (cur == parent) return true;
            android.view.ViewParent p = cur.getParent();
            cur = p instanceof View ? (View) p : null;
        }
        return false;
    }

    private static boolean focusGridChild(TvRecyclerView rv, int preferPos) {
        try {
            if (rv == null || rv.getVisibility() != View.VISIBLE || rv.getChildCount() == 0) return false;
            View target = null;
            for (int i = 0; i < rv.getChildCount(); i++) {
                View child = rv.getChildAt(i);
                if (child == null) continue;
                RecyclerView.ViewHolder vh = rv.getChildViewHolder(child);
                if (vh != null && vh.getAdapterPosition() == preferPos) {
                    target = child;
                    break;
                }
            }
            if (target == null) target = rv.getChildAt(0);
            if (target == null) return false;
            return target.requestFocus();
        } catch (Throwable ignored) {
            return false;
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        uiActive = false;
        SourceProbeManager.get().pauseFor(this, true);
        SourceProbeManager.get().cancelAll(this);
    }

    private void initView() {
        EventBus.getDefault().register(this);
        SourceProbeManager.get().attach(this, probeListener);
        probeListenerBound = true;
        llLayout = findViewById(R.id.llLayout);
        mSearchTitle = findViewById(R.id.mSearchTitle);
        mGridView = findViewById(R.id.mGridView);
        mGridViewWord = findViewById(R.id.mGridViewWord);
        mGridViewFilter = findViewById(R.id.mGridViewFilter);

        mGridViewWord.setHasFixedSize(true);
        mGridViewWord.setLayoutManager(new V7LinearLayoutManager(this.mContext, 1, false));
        spListAdapter = new FastListAdapter();
        mGridViewWord.setAdapter(spListAdapter);

//        mGridViewWord.setFocusable(true);
//        mGridViewWord.setOnFocusChangeListener(new View.OnFocusChangeListener() {
//            @Override
//            public void onFocusChange(View itemView, boolean hasFocus) {}
//        });

        mGridViewWord.addOnChildAttachStateChangeListener(new RecyclerView.OnChildAttachStateChangeListener() {
            @Override
            public void onChildViewAttachedToWindow(@NonNull View child) {
                child.setFocusable(true);
                child.setOnFocusChangeListener(focusChangeListener);
                TextView t = (TextView) child;
                if (t.getText() == getString(R.string.fs_show_all)) {
                    t.requestFocus();
                }
//                if (child.isFocusable() && null == child.getOnFocusChangeListener()) {
//                    child.setOnFocusChangeListener(focusChangeListener);
//                }
            }

            @Override
            public void onChildViewDetachedFromWindow(@NonNull View view) {
                view.setOnFocusChangeListener(null);
            }
        });

        spListAdapter.setOnItemClickListener(new BaseQuickAdapter.OnItemClickListener() {
            @Override
            public void onItemClick(BaseQuickAdapter adapter, View view, int position) {
                String spName = spListAdapter.getItem(position);
                filterResult(spName);
            }
        });
        // 添加选中放大效果
        mGridView.setOnItemListener(new TvRecyclerView.OnItemListener() {
            @Override
            public void onItemPreSelected(TvRecyclerView parent, View itemView, int position) {
                itemView.animate().scaleX(1.0f).scaleY(1.0f).setDuration(300).setInterpolator(new BounceInterpolator()).start();
            }

            @Override
            public void onItemSelected(TvRecyclerView parent, View itemView, int position) {
                lastGridPos = position;
                itemView.animate().scaleX(1.2f).scaleY(1.2f).setDuration(300).setInterpolator(new BounceInterpolator()).start();
            }

            @Override
            public void onItemClick(TvRecyclerView parent, View itemView, int position) {

            }
        });
        // mGridView.setHasFixedSize(true);
        mGridView.setLayoutManager(new V7GridLayoutManager(this.mContext, isBaseOnWidth() ? 4 : 5));

        searchAdapter = new FastSearchAdapter();
        mGridView.setAdapter(searchAdapter);

        searchAdapter.setOnItemClickListener(new BaseQuickAdapter.OnItemClickListener() {
            @Override
            public void onItemClick(BaseQuickAdapter adapter, View view, int position) {
                FastClickCheckUtil.check(view);
                Movie.Video video = searchAdapter.getData().get(position);
                if (video != null) {
                    abortSearchForDetail();
                    Bundle bundle = new Bundle();
                    bundle.putString("id", video.id);
                    bundle.putString("sourceKey", video.sourceKey);
                    jumpActivity(DetailActivity.class, bundle);
                }
            }
        });

        mGridViewFilter.setLayoutManager(new V7GridLayoutManager(this.mContext, isBaseOnWidth() ? 4 : 5));
        searchAdapterFilter = new FastSearchAdapter();
        mGridViewFilter.setAdapter(searchAdapterFilter);
        mGridViewFilter.setOnItemListener(new TvRecyclerView.OnItemListener() {
            @Override
            public void onItemPreSelected(TvRecyclerView parent, View itemView, int position) {
                itemView.animate().scaleX(1.0f).scaleY(1.0f).setDuration(300).setInterpolator(new BounceInterpolator()).start();
            }

            @Override
            public void onItemSelected(TvRecyclerView parent, View itemView, int position) {
                lastFilterPos = position;
                itemView.animate().scaleX(1.2f).scaleY(1.2f).setDuration(300).setInterpolator(new BounceInterpolator()).start();
            }

            @Override
            public void onItemClick(TvRecyclerView parent, View itemView, int position) {
            }
        });
        searchAdapterFilter.setOnItemClickListener(new BaseQuickAdapter.OnItemClickListener() {
            @Override
            public void onItemClick(BaseQuickAdapter adapter, View view, int position) {
                FastClickCheckUtil.check(view);
                Movie.Video video = searchAdapterFilter.getData().get(position);
                if (video != null) {
                    abortSearchForDetail();
                    Bundle bundle = new Bundle();
                    bundle.putString("id", video.id);
                    bundle.putString("sourceKey", video.sourceKey);
                    jumpActivity(DetailActivity.class, bundle);
                }
            }
        });

        setLoadSir(llLayout);

        // 分词
        searchWordAdapter = new SearchWordAdapter();
        mGridViewWordFenci = findViewById(R.id.mGridViewWordFenci);
        mGridViewWordFenci.setAdapter(searchWordAdapter);
        mGridViewWordFenci.setLayoutManager(new V7LinearLayoutManager(this.mContext, 0, false));
        searchWordAdapter.setOnItemClickListener(new BaseQuickAdapter.OnItemClickListener() {
            @Override
            public void onItemClick(BaseQuickAdapter adapter, View view, int position) {
                String str = searchWordAdapter.getData().get(position);
                search(str);
            }
        });
        searchWordAdapter.setNewData(new ArrayList<>());
        // Empty segmentation bar must never take focus (it has no visible item,
        // so DPAD would be swallowed and the page would look frozen).
        mGridViewWordFenci.setVisibility(View.GONE);
    }

    private void initViewModel() {
        sourceViewModel = new ViewModelProvider(this).get(SourceViewModel.class);
    }

    /** Stop the current search round completely before opening detail/play. */
    private void abortSearchForDetail() {
        try {
            cancel();
            searchRunning = false;
            searchFinished = true;
            allRunCount.set(0);
            if (searchExecutorService != null) {
                searchExecutorService.shutdownNow();
                searchExecutorService = null;
                JsLoader.stopAll();
            }
            SourceProbeManager.get().cancelAll(this);
        } catch (Throwable th) {
            th.printStackTrace();
        }
    }

    private void filterResult(String spName) {
        if (spName == getString(R.string.fs_show_all)) {
            isFilterMode = false;
            searchFilterKey = "";
            mGridView.setVisibility(View.VISIBLE);
            mGridViewFilter.setVisibility(View.GONE);
            if (uiActive && !searchRunning) ProbeDotHelper.probeVisible(mGridView, searchAdapter.getData());
            return;
        }
        String key = spNames.get(spName);
        if (key == null || key.isEmpty()) return;

        if (isFilterMode && key.equals(searchFilterKey)) return;
        searchFilterKey = key;
        isFilterMode = true;

        List<Movie.Video> list = resultVods.get(key);
        if (list == null) return;
        // Keep an independent copy so later mutations of resultVods never desync
        // the adapter's data from what RecyclerView has laid out.
        searchAdapterFilter.setNewData(new ArrayList<>(list));
        mGridView.setVisibility(View.GONE);
        mGridViewFilter.setVisibility(View.VISIBLE);
        if (uiActive && !searchRunning) ProbeDotHelper.probeVisible(mGridViewFilter, searchAdapterFilter.getData());
    }

    private void fenci() {
        if (!quickSearchWord.isEmpty()) return; // 如果经有分词了，不再进行二次分词
        // 分词
        OkGo.<String>get("https://api.yesapi.cn/?service=App.Scws.GetWords&text=" + searchTitle + "&app_key=CEE4B8A091578B252AC4C92FB4E893C3&sign=CB7602F3AC922808AF5D475D8DA33302")
                .tag("fenci")
                .execute(new AbsCallback<String>() {
                    @Override
                    public String convertResponse(okhttp3.Response response) throws Throwable {
                        if (response.body() != null) {
                            return response.body().string();
                        } else {
                            throw new IllegalStateException("网络请求错误");
                        }
                    }

                    @Override
                    public void onSuccess(Response<String> response) {
                        String json = response.body();
                        quickSearchWord.clear();
                        try {
                            JsonObject resJson = JsonParser.parseString(json).getAsJsonObject();
                            JsonElement wordsJson = resJson.get("data").getAsJsonObject().get("words");

                            for (JsonElement je : wordsJson.getAsJsonArray()) {
                                quickSearchWord.add(je.getAsJsonObject().get("word").getAsString());
                            }
                        } catch (Throwable th) {
                            th.printStackTrace();
                        }
                        quickSearchWord.add(searchTitle);
                        EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_QUICK_SEARCH_WORD, quickSearchWord));
                    }

                    @Override
                    public void onError(Response<String> response) {
                        super.onError(response);
                    }
                });
    }

    private void initCheckedSourcesForSearch() {
        mCheckSources = SearchHelper.getSourcesForSearch();
    }

    private void initData() {
        initCheckedSourcesForSearch();
        Intent intent = getIntent();
        if (intent != null && intent.hasExtra("title")) {
            String title = intent.getStringExtra("title");
            autoPlayOnFinish = pendingAutoPlay || intent.getBooleanExtra("autoplay", false);
            pendingAutoPlay = false;
            startSearchSafely(title);
        }
    }

    // Voice/deep-link cold start can launch FastSearchActivity before HomeActivity,
    // which is the only place that normally loads ApiConfig and the spider jar.
    private void startSearchSafely(final String title) {
        showLoading();
        if (ApiConfig.get().getSourceBeanList() != null && !ApiConfig.get().getSourceBeanList().isEmpty()) {
            search(title);
            return;
        }
        ApiConfig.get().loadConfig(true, new ApiConfig.LoadConfigCallback() {
            @Override
            public void success() {
                runOnUiThread(() -> {
                    if (!isFinishing() && !isDestroyed()) ensureJarThenSearch(title);
                });
            }

            @Override
            public void retry() {
                runOnUiThread(() -> searchIfAlive(title));
            }

            @Override
            public void error(String msg) {
                runOnUiThread(() -> searchIfAlive(title));
            }
        }, this);
    }

    private void ensureJarThenSearch(final String title) {
        String spider = ApiConfig.get().getSpider();
        if (spider == null || spider.isEmpty()) {
            searchIfAlive(title);
            return;
        }
        ApiConfig.get().loadJar(true, spider, new ApiConfig.LoadConfigCallback() {
            @Override
            public void success() {
                runOnUiThread(() -> searchIfAlive(title));
            }

            @Override
            public void retry() {
                runOnUiThread(() -> searchIfAlive(title));
            }

            @Override
            public void error(String msg) {
                runOnUiThread(() -> searchIfAlive(title));
            }
        });
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void server(ServerEvent event) {
        if (event.type == ServerEvent.SERVER_SEARCH) {
            String title = (String) event.obj;
            autoPlayOnFinish = pendingAutoPlay;
            pendingAutoPlay = false;
            startSearchSafely(title);
        }
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void refresh(RefreshEvent event) {
        if (mSearchTitle != null) {
//            mSearchTitle.setText(String.format(getString(R.string.fs_results) + " : %d/%d", finishedCount, spNames.size()));
            finishedCount = searchAdapter.getData().size();
            mSearchTitle.setText(String.format(getString(R.string.fs_results) + " : %d", finishedCount));
        }
        if (event.type == RefreshEvent.TYPE_SEARCH_RESULT) {
            try {
                searchData(event.obj == null ? null : (AbsXml) event.obj);
            } catch (Exception e) {
                searchData(null);
            }
        } else if (event.type == RefreshEvent.TYPE_QUICK_SEARCH_WORD) {
            if (event.obj != null) {
                List<String> data = (List<String>) event.obj;
                searchWordAdapter.setNewData(data);
                mGridViewWordFenci.setVisibility(data == null || data.isEmpty() ? View.GONE : View.VISIBLE);
            }
        }
    }

    private void searchIfAlive(String title) {
        if (isFinishing() || isDestroyed()) return;
        search(title);
    }

    private void search(String title) {
        // On cold-start voice search, ApiConfig may have been loaded after initData(),
        // so refresh the checked-source map against the loaded config before searching.
        initCheckedSourcesForSearch();
        cancel();
        SourceProbeManager.get().cancelAll(this);
        // Start probing visible cards while results are still streaming in, so
        // the first dots settle within ~5s of starting the search.
        SourceProbeManager.get().pauseFor(this, false);
        searchRunning = true;
        searchFinished = false;
        showLoading();
        this.searchTitle = title;
        fenci();
        mGridView.setVisibility(View.INVISIBLE);
        mGridViewFilter.setVisibility(View.GONE);
        searchAdapter.setNewData(new ArrayList<>());
        searchAdapterFilter.setNewData(new ArrayList<>());

        spListAdapter.reset();
        resultVods.clear();
        searchFilterKey = "";
        isFilterMode = false;
        lastGridPos = 0;
        lastFilterPos = 0;
        spNames.clear();
        finishedCount = 0;

        searchResult();
    }

    private ExecutorService searchExecutorService = null;
    private final AtomicInteger allRunCount = new AtomicInteger(0);

    private void searchResult() {
        try {
            if (searchExecutorService != null) {
                searchExecutorService.shutdownNow();
                searchExecutorService = null;
                JsLoader.stopAll();
            }
        } catch (Throwable th) {
            th.printStackTrace();
        } finally {
            searchAdapter.setNewData(new ArrayList<>());
            searchAdapterFilter.setNewData(new ArrayList<>());
            allRunCount.set(0);
        }
        int searchThreads = 5;
        try {
            searchThreads = Hawk.get(HawkConfig.SEARCH_THREADS, 5);
        } catch (Throwable ignored) {
        }
        if (searchThreads < 1) searchThreads = 1;
        if (searchThreads > 16) searchThreads = 16;
        searchExecutorService = Executors.newFixedThreadPool(searchThreads);
        List<SourceBean> searchRequestList = new ArrayList<>();
        searchRequestList.addAll(ApiConfig.get().getSourceBeanList());
        SourceBean home = ApiConfig.get().getHomeSourceBean();
        searchRequestList.remove(home);
        // Start with the sources that played / probed best in previous runs;
        // untested sources keep their configured order (stable sort, score 0.5).
        PlayStatsManager.sortSources(searchRequestList);
        if (home != null) searchRequestList.add(0, home);

        ArrayList<String> siteKey = new ArrayList<>();
        ArrayList<String> hots = new ArrayList<>();

        spListAdapter.setNewData(hots);
        spListAdapter.addData(getString(R.string.fs_show_all));
        for (SourceBean bean : searchRequestList) {
            if (bean == null || !bean.isSearchable()) {
                continue;
            }
            if (mCheckSources != null && !mCheckSources.containsKey(bean.getKey())) {
                continue;
            }
            siteKey.add(bean.getKey());
            this.spNames.put(bean.getName(), bean.getKey());
            allRunCount.incrementAndGet();
        }

        if (siteKey.isEmpty()) {
            searchRunning = false;
            searchFinished = true;
            if (uiActive) SourceProbeManager.get().pauseFor(this, false);
            showEmpty();
        }
        for (String key : siteKey) {
            searchExecutorService.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        sourceViewModel.getSearch(key, searchTitle);
                    } catch (Exception e) {

                    }
                }
            });
        }
    }

    // 向过滤栏添加有结果的spname
    private String addWordAdapterIfNeed(String key) {
        try {
            String name = "";
            for (String n : spNames.keySet()) {
                if (spNames.get(n) == key) {
                    name = n;
                }
            }
            if (name == "") return key;

            List<String> names = spListAdapter.getData();
            for (int i = 0; i < names.size(); ++i) {
                if (name == names.get(i)) {
                    return key;
                }
            }

            spListAdapter.addData(name);
            return key;
        } catch (Exception e) {
            return key;
        }
    }

    private void searchData(AbsXml absXml) {
        String lastSourceKey = "";
        boolean filterTouched = false;

        if (absXml != null && absXml.movie != null && absXml.movie.videoList != null && absXml.movie.videoList.size() > 0) {
            List<Movie.Video> data = new ArrayList<>();
            for (Movie.Video video : absXml.movie.videoList) {
                data.add(video);
                if (!resultVods.containsKey(video.sourceKey)) {
                    resultVods.put(video.sourceKey, new ArrayList<Movie.Video>());
                }
                resultVods.get(video.sourceKey).add(video);
                if (isFilterMode && video.sourceKey != null && video.sourceKey.equals(searchFilterKey)) {
                    filterTouched = true;
                }
                if (video.sourceKey != lastSourceKey) {
                    lastSourceKey = this.addWordAdapterIfNeed(video.sourceKey);
                }
            }

            if (searchAdapter.getData().size() > 0) {
                searchAdapter.addData(data);
            } else {
                showSuccess();
                if (!isFilterMode)
                    mGridView.setVisibility(View.VISIBLE);
                searchAdapter.setNewData(data);
            }
            // Keep the filtered grid in sync while the aggregated search is still streaming in.
            if (filterTouched) {
                List<Movie.Video> filtered = resultVods.get(searchFilterKey);
                if (filtered != null) {
                    searchAdapterFilter.setNewData(new ArrayList<>(filtered));
                }
            }
        }

        int count = allRunCount.decrementAndGet();
        if (count == 0 && !searchFinished) {
            searchFinished = true;
            searchRunning = false;
            if (searchAdapter.getData().size() <= 0) {
                showEmpty();
            }
            cancel();
            broadcastSearchResult();
            if (autoPlayOnFinish) {
                autoPlayOnFinish = false;
                if (!searchAdapter.getData().isEmpty()) {
                    Intent play = new Intent("com.github.tvbox.osc.action.AUTO_PLAY");
                    play.setPackage(getPackageName());
                    play.putExtra("title", searchTitle);
                    play.putExtra("index", 0);
                    sendBroadcast(play);
                    Log.i("VoiceBridge", "voice auto play requested for " + searchTitle);
                }
            }
            // Only probe when the page is actually on screen; if the user left,
            // onStart() will resume probing when they come back.
            if (uiActive) {
                SourceProbeManager.get().pauseFor(this, false);
                probeVisibleCards();
            }
        }
    }

    private void probeVisibleCards() {
        try {
            if (isFilterMode) {
                ProbeDotHelper.probeVisible(mGridViewFilter, searchAdapterFilter.getData());
            } else {
                ProbeDotHelper.probeVisible(mGridView, searchAdapter.getData());
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * Exposes the aggregated search result to external voice assistants
     * Exposes the aggregated search result to external voice assistants.
     */
    private void broadcastSearchResult() {
        try {
            List<Movie.Video> list = searchAdapter.getData();
            // keep the results in memory for auto-change-site / AUTO_PLAY
            SearchResultStore.set(searchTitle, list);
            JsonArray arr = new JsonArray();
            for (Movie.Video v : list) {
                if (v == null) continue;
                JsonObject o = new JsonObject();
                o.addProperty("sourceKey", v.sourceKey == null ? "" : v.sourceKey);
                String sourceName = "";
                try {
                    SourceBean sb = ApiConfig.get().getSource(v.sourceKey);
                    if (sb != null && sb.getName() != null) sourceName = sb.getName();
                } catch (Throwable ignored) {
                }
                o.addProperty("sourceName", sourceName);
                o.addProperty("id", v.id == null ? "" : v.id);
                o.addProperty("name", v.name == null ? "" : v.name);
                o.addProperty("year", v.year);
                o.addProperty("note", v.note == null ? "" : v.note);
                o.addProperty("type", v.type == null ? "" : v.type);
                o.addProperty("pic", v.pic == null ? "" : v.pic);
                arr.add(o);
            }
            String json = arr.toString();
            File dir = getExternalFilesDir(null);
            if (dir == null) dir = getFilesDir();
            if (!dir.exists()) dir.mkdirs();
            File out = new File(dir, "voice_search.json");
            File tmp = new File(dir, "voice_search.json.tmp");
            FileOutputStream fos = new FileOutputStream(tmp);
            OutputStreamWriter w = new OutputStreamWriter(fos, StandardCharsets.UTF_8);
            w.write(json);
            w.flush();
            w.close();
            fos.close();
            if (out.exists()) out.delete();
            tmp.renameTo(out);
            Intent i = new Intent("com.github.tvbox.osc.action.SEARCH_RESULT");
            i.putExtra("title", searchTitle);
            i.putExtra("count", list.size());
            i.putExtra("path", out.getAbsolutePath());
            if (json.length() <= 200000) i.putExtra("json", json);
            sendBroadcast(i);
            Log.i("VoiceBridge", "search result broadcast count=" + list.size() + " path=" + out.getAbsolutePath());
        } catch (Throwable t) {
            Log.w("VoiceBridge", "broadcastSearchResult fail", t);
        }
    }

    private void cancel() {
        OkGo.getInstance().cancelTag("search");
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        cancel();
        try {
            if (searchExecutorService != null) {
                searchExecutorService.shutdownNow();
                searchExecutorService = null;
                // Only stop the shared JS HTTP calls when this page is the active
                // search page; otherwise a background destroy would kill the
                // search running on top of us.
                if (SourceProbeManager.get().isOwner(this)) JsLoader.stopAll();
            }
        } catch (Throwable th) {
            th.printStackTrace();
        }
        if (probeListenerBound) {
            probeListenerBound = false;
            SourceProbeManager.get().detach(this);
        }
        EventBus.getDefault().unregister(this);
    }
}
