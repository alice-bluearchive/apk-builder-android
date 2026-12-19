package com.apkbuilder.studio.ui;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.drawable.ColorDrawable;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 命令面板（照 VS Code 的 Ctrl+Shift+P 做的）：屏幕顶部一个筛选输入框，
 * 下面实时过滤出来的命令列表，点一行就执行并关闭。
 *
 * 内置命令（构建 / 安装 APK / 保存 / 扩展管理…）和扩展注册的命令都在这一张表里，
 * 手机上不用再翻 ⋯ 菜单。
 */
public final class CommandPalette {

    private CommandPalette() {
    }

    /**
     * @param titles  命令名（按传入顺序展示）
     * @param actions 与 titles 一一对应的动作
     */
    public static void show(final Activity a, final String[] titles, final Runnable[] actions) {
        if (a == null || a.isFinishing() || titles == null || actions == null) return;

        final List<Integer> shown = new ArrayList<>();
        final Dialog dlg = new Dialog(a);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);

        final LinearLayout root = new LinearLayout(a);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Theme.SURFACE);

        final EditText search = new EditText(a);
        search.setSingleLine(true);
        search.setHint("输入命令名筛选…（构建 / 格式化 / 安装…）");
        search.setHintTextColor(Theme.TEXT_FAINT);
        search.setTextColor(Theme.TEXT);
        search.setTextSize(14f);
        search.setBackground(null);
        search.setPadding(dp(a, 14), dp(a, 12), dp(a, 14), dp(a, 12));
        root.addView(search, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        View line = new View(a);
        line.setBackgroundColor(Theme.LINE);
        root.addView(line, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));

        int listH = Math.min(dp(a, 380), (int) (a.getResources().getDisplayMetrics().heightPixels * 0.56f));
        FrameLayout listBox = new FrameLayout(a);
        root.addView(listBox, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, listH));

        final ListView list = new ListView(a);
        list.setDivider(null);
        list.setDividerHeight(0);
        list.setBackgroundColor(Theme.SURFACE);
        list.setCacheColorHint(0);
        listBox.addView(list, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        final TextView empty = new TextView(a);
        empty.setText("没有匹配的命令");
        empty.setTextSize(12f);
        empty.setTextColor(Theme.TEXT_FAINT);
        empty.setGravity(Gravity.CENTER);
        empty.setVisibility(View.GONE);
        listBox.addView(empty, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        final BaseAdapter adapter = new BaseAdapter() {
            @Override
            public int getCount() {
                return shown.size();
            }

            @Override
            public Object getItem(int i) {
                return titles[shown.get(i)];
            }

            @Override
            public long getItemId(int i) {
                return shown.get(i);
            }

            @Override
            public View getView(int pos, View convert, ViewGroup parent) {
                TextView tv = convert instanceof TextView ? (TextView) convert : new TextView(a);
                tv.setText(titles[shown.get(pos)]);
                tv.setTextSize(13f);
                tv.setTextColor(Theme.TEXT);
                tv.setSingleLine(true);
                tv.setEllipsize(TextUtils.TruncateAt.END);
                tv.setPadding(dp(a, 14), dp(a, 11), dp(a, 14), dp(a, 11));
                tv.setBackgroundColor(Theme.SURFACE);
                return tv;
            }
        };
        list.setAdapter(adapter);

        final Runnable applyFilter = () -> {
            String q = search.getText().toString().trim().toLowerCase(Locale.ROOT);
            shown.clear();
            for (int i = 0; i < titles.length; i++) {
                if (titles[i] == null) continue;
                if (q.isEmpty() || titles[i].toLowerCase(Locale.ROOT).contains(q)) shown.add(i);
            }
            adapter.notifyDataSetChanged();
            empty.setVisibility(shown.isEmpty() ? View.VISIBLE : View.GONE);
            list.setVisibility(shown.isEmpty() ? View.GONE : View.VISIBLE);
            if (!shown.isEmpty()) list.setSelection(0);
        };
        search.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                applyFilter.run();
            }
        });

        list.setOnItemClickListener((parent, view, pos, id) -> {
            if (pos < 0 || pos >= shown.size()) return;
            final Runnable action = actions[shown.get(pos)];
            dlg.dismiss();
            if (action != null) a.getWindow().getDecorView().post(action);
        });

        dlg.setContentView(root);
        Window w = dlg.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Theme.SURFACE));
            w.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT);
            w.setGravity(Gravity.TOP);
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.y = dp(a, 42);
            w.setAttributes(lp);
            w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                    | WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        }
        dlg.show();
        search.requestFocus();
        applyFilter.run();
    }

    private static int dp(Activity a, int v) {
        return Theme.dp(a, v);
    }
}
