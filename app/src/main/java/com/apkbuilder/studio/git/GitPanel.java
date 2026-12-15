package com.apkbuilder.studio.git;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.text.InputType;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import com.apkbuilder.studio.ui.Theme;
import com.apkbuilder.studio.ui.ToolIcon;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * Git 工具窗口，布局照 Android Studio 的 Git 面板：
 *
 * <pre>
 * ┌───────────────────────────────────────────┐
 * │ ⑂ main ▾                  ✓   ⟳   ⋯      │ 分支栏 32dp
 * ├───────────────────────────────────────────┤
 * │ Changes 3 │ Log                           │ 小标签 28dp
 * ├───────────────────────────────────────────┤
 * │ 更改 (2)                                  │
 * │  M  build.gradle                          │
 * │  ?  README.md                             │
 * │ 已暂存 (1)                                 │
 * │  A  hello.txt                             │
 * └───────────────────────────────────────────┘
 * </pre>
 *
 * 数据全部来自内置用户态的 git（见 {@link GitRunner}），不做本地缓存：
 * 手机上的工程通常很小，每次刷新几百毫秒，比维护一套「什么时候失效」的缓存省心。
 */
public final class GitPanel extends LinearLayout {

    public interface Host {
        /** 内置用户态的环境变量（PATH / HOME / LD_LIBRARY_PATH…） */
        String[] env();

        /** $PREFIX/bin/git 的绝对路径，用户态还没解压时返回 null */
        String gitBin();

        /** 当前工程目录（可以是子目录，GitRunner 会往上找 .git） */
        File projectRoot();

        /** 打开某个文件的 diff 标签页 */
        void openDiff(GitChange change);

        void toast(String msg);

        void onBranchChanged(String branch);

        void openInTerminal(File dir);
    }

    private static final int MODE_CHANGES = 0;
    private static final int MODE_LOG = 1;

    private final Host host;
    private final android.os.Handler main =
            new android.os.Handler(android.os.Looper.getMainLooper());

    private final TextView branchName;
    private final ToolIcon branchChevron;
    private final Tab changesTab;
    private final Tab logTab;
    private final FrameLayout content;
    private final ListView changeList;
    private final ListView logList;
    private final LinearLayout emptyBox;
    private final TextView emptyTitle;
    private final TextView emptyText;
    private final TextView emptyAction;

    private final List<Object> rows = new ArrayList<>();
    private final List<GitCommit> commits = new ArrayList<>();
    private final ChangeAdapter changeAdapter = new ChangeAdapter();
    private final LogAdapter logAdapter = new LogAdapter();

    private GitRepo repo;
    private String branch = "";
    private int mode = MODE_CHANGES;
    private int generation;
    private boolean loading;

    public GitPanel(Context c, Host host) {
        super(c);
        this.host = host;
        setOrientation(VERTICAL);
        setBackgroundColor(Theme.BG);

        /* ---------------- 分支栏 ---------------- */
        LinearLayout bar = new LinearLayout(c);
        bar.setOrientation(HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(Theme.SURFACE);
        bar.setPadding(Theme.dp(c, 8), 0, Theme.dp(c, 2), 0);

        ToolIcon bi = new ToolIcon(c, ToolIcon.BRANCH, 12);
        bi.setColor(Theme.TEXT_DIM);
        bar.addView(bi, new LinearLayout.LayoutParams(Theme.dp(c, 14), Theme.dp(c, 14)));

        branchName = new TextView(c);
        branchName.setTextSize(11f);
        branchName.setTypeface(Typeface.DEFAULT_BOLD);
        branchName.setTextColor(Theme.TEXT);
        branchName.setSingleLine(true);
        branchName.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        branchName.setPadding(Theme.dp(c, 6), 0, 0, 0);
        bar.addView(branchName, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        branchChevron = new ToolIcon(c, ToolIcon.CHEVRON, 8);
        branchChevron.setColor(Theme.TEXT_FAINT);
        LinearLayout.LayoutParams chp = new LinearLayout.LayoutParams(
                Theme.dp(c, 8), Theme.dp(c, 8));
        chp.leftMargin = Theme.dp(c, 2);
        chp.rightMargin = Theme.dp(c, 2);
        bar.addView(branchChevron, chp);

        /* 分支名 + 箭头整体可点，弹出分支菜单 */
        bar.setOnClickListener(v -> showBranchMenu());
        bar.setClickable(true);
        bar.addView(commitButton());
        bar.addView(iconBtn(ToolIcon.REFRESH, "刷新", v -> refresh()));
        bar.addView(iconBtn(ToolIcon.MORE, "更多", v -> showMoreMenu()));

        addView(bar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Theme.dp(c, 32)));

        View barLine = new View(c);
        barLine.setBackgroundColor(Theme.LINE);
        addView(barLine, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));

        /* ---------------- 小标签 ---------------- */
        LinearLayout tabs = new LinearLayout(c);
        tabs.setOrientation(HORIZONTAL);
        tabs.setBackgroundColor(Theme.SURFACE);
        tabs.setPadding(Theme.dp(c, 4), 0, 0, 0);

        changesTab = new Tab(c, "Changes");
        changesTab.setOnClickListener(v -> setMode(MODE_CHANGES));
        tabs.addView(changesTab, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));

        logTab = new Tab(c, "Log");
        logTab.setOnClickListener(v -> setMode(MODE_LOG));
        tabs.addView(logTab, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));

        addView(tabs, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Theme.dp(c, 27)));

        /* ---------------- 内容 ---------------- */
        content = new FrameLayout(c);
        addView(content, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        changeList = new ListView(c);
        changeList.setDivider(null);
        changeList.setDividerHeight(0);
        changeList.setCacheColorHint(0);
        changeList.setVerticalScrollBarEnabled(false);
        changeList.setBackgroundColor(Theme.BG);
        changeList.setAdapter(changeAdapter);
        changeList.setOnItemClickListener((p, v, pos, id) -> {
            Object o = rows.get(pos);
            if (o instanceof GitChange) host.openDiff((GitChange) o);
        });
        changeList.setOnItemLongClickListener((p, v, pos, id) -> {
            Object o = rows.get(pos);
            if (o instanceof GitChange) showChangeMenu((GitChange) o);
            return true;
        });
        content.addView(changeList, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        logList = new ListView(c);
        logList.setDivider(null);
        logList.setDividerHeight(0);
        logList.setCacheColorHint(0);
        logList.setVerticalScrollBarEnabled(false);
        logList.setBackgroundColor(Theme.BG);
        logList.setAdapter(logAdapter);
        logList.setOnItemClickListener((p, v, pos, id) -> showCommitDetail(commits.get(pos)));
        logList.setVisibility(GONE);
        content.addView(logList, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        /* ---------------- 空状态 ---------------- */
        emptyBox = new LinearLayout(c);
        emptyBox.setOrientation(VERTICAL);
        emptyBox.setGravity(Gravity.CENTER);
        emptyBox.setPadding(Theme.dp(c, 18), 0, Theme.dp(c, 18), 0);
        emptyBox.setVisibility(GONE);

        emptyTitle = new TextView(c);
        emptyTitle.setTextSize(12f);
        emptyTitle.setTextColor(Theme.TEXT_DIM);
        emptyTitle.setGravity(Gravity.CENTER);
        emptyBox.addView(emptyTitle);

        emptyText = new TextView(c);
        emptyText.setTextSize(10.5f);
        emptyText.setTextColor(Theme.TEXT_FAINT);
        emptyText.setGravity(Gravity.CENTER);
        emptyText.setPadding(0, Theme.dp(c, 6), 0, 0);
        emptyBox.addView(emptyText);

        emptyAction = new TextView(c);
        emptyAction.setTextSize(11f);
        emptyAction.setTextColor(Theme.ACCENT);
        emptyAction.setGravity(Gravity.CENTER);
        emptyAction.setPadding(Theme.dp(c, 14), Theme.dp(c, 8),
                Theme.dp(c, 14), Theme.dp(c, 8));
        emptyAction.setVisibility(GONE);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        alp.topMargin = Theme.dp(c, 10);
        emptyBox.addView(emptyAction, alp);

        content.addView(emptyBox, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        setMode(MODE_CHANGES);
        showEmpty("正在读取 Git 状态…", "", null, null);
    }

    /* ============================ 刷新 ============================ */

    public void refresh() {
        final File root = host.projectRoot();
        final String bin = host.gitBin();
        final String[] env = host.env();

        if (root == null) {
            showEmpty("没有打开的工程", "在左侧 Project 里打开一个目录，或者在终端里 cd 进去", null, null);
            return;
        }
        if (bin == null || !new File(bin).exists()) {
            showEmpty("用户态还没就绪", "首次启动要解压运行环境，稍等一会儿再点刷新", "重试",
                    this::refresh);
            return;
        }

        final int gen = ++generation;
        loading = true;

        new Thread(() -> {
            File repoRoot = GitRunner.findRepoRoot(root);
            if (repoRoot == null) {
                ui(() -> {
                    if (gen != generation) return;
                    loading = false;
                    repo = null;
                    branch = "";
                    branchName.setText("未初始化");
                    host.onBranchChanged("");
                    showEmpty("这里还不是 Git 仓库", root.getAbsolutePath(), "初始化仓库",
                            this::initRepo);
                });
                return;
            }

            GitRunner runner = new GitRunner(repoRoot, bin, env,
                    prefs().getString("git_user", "TermIDE"),
                    prefs().getString("git_email", "termide@localhost"));
            GitRepo r = new GitRepo(runner);
            String br = r.branch();
            List<GitChange> ch = r.changes();
            List<GitCommit> lg = r.log(60);

            ui(() -> {
                if (gen != generation) return;
                loading = false;
                repo = r;
                branch = br;
                branchName.setText(br == null || br.isEmpty() ? "（无分支）" : br);
                host.onBranchChanged(br);
                bindChanges(ch);
                commits.clear();
                commits.addAll(lg);
                logAdapter.notifyDataSetChanged();
                logTab.setCount(lg.size());
                logTab.setCountVisible(!lg.isEmpty());
            });
        }, "git-refresh").start();
    }

    private android.content.SharedPreferences prefs() {
        return getContext().getSharedPreferences("termide", Context.MODE_PRIVATE);
    }

    private void bindChanges(List<GitChange> all) {
        rows.clear();
        List<GitChange> staged = new ArrayList<>();
        List<GitChange> unstaged = new ArrayList<>();
        for (GitChange c : all) {
            (c.staged ? staged : unstaged).add(c);
        }
        if (!staged.isEmpty()) {
            rows.add("已暂存 (" + staged.size() + ")");
            rows.addAll(staged);
        }
        if (!unstaged.isEmpty()) {
            rows.add((staged.isEmpty() ? "更改" : "未暂存") + " (" + unstaged.size() + ")");
            rows.addAll(unstaged);
        }
        changeAdapter.notifyDataSetChanged();
        changesTab.setCount(all.size());
        changesTab.setCountVisible(!all.isEmpty());

        if (all.isEmpty()) {
            showEmpty("工作区干净", "没有需要提交的改动", "刷新", this::refresh);
        } else {
            hideEmpty();
        }
        changeList.setVisibility(mode == MODE_CHANGES ? VISIBLE : GONE);
    }

    private void showEmpty(String title, String text, String action, Runnable onClick) {
        emptyTitle.setText(title);
        emptyText.setText(text);
        emptyText.setVisibility(text == null || text.isEmpty() ? GONE : VISIBLE);
        if (action == null) {
            emptyAction.setVisibility(GONE);
            emptyAction.setOnClickListener(null);
        } else {
            emptyAction.setText(action);
            emptyAction.setVisibility(VISIBLE);
            emptyAction.setOnClickListener(v -> onClick.run());
        }
        emptyBox.setVisibility(VISIBLE);
        changeList.setVisibility(GONE);
        logList.setVisibility(GONE);
    }

    private void hideEmpty() {
        emptyBox.setVisibility(GONE);
        if (mode == MODE_CHANGES) {
            changeList.setVisibility(VISIBLE);
            logList.setVisibility(GONE);
        } else {
            changeList.setVisibility(GONE);
            logList.setVisibility(VISIBLE);
        }
    }

    private void setMode(int m) {
        mode = m;
        changesTab.setActive(m == MODE_CHANGES);
        logTab.setActive(m == MODE_LOG);

        /* 切页签时按当前数据决定显示列表还是空状态，避免出现一片空白 */
        if (m == MODE_LOG && commits.isEmpty()) {
            showEmpty("还没有提交", "第一次提交之后，这里会出现提交记录", null, null);
            return;
        }
        if (m == MODE_CHANGES && rows.isEmpty()) {
            showEmpty("工作区干净", "没有需要提交的改动", "刷新", this::refresh);
            return;
        }
        hideEmpty();
    }

    /* ============================ 操作 ============================ */

    private void initRepo() {        if (repo == null) {
            File root = host.projectRoot();
            String bin = host.gitBin();
            if (root == null || bin == null) return;
            repo = new GitRepo(new GitRunner(root, bin, host.env(),
                    prefs().getString("git_user", "TermIDE"),
                    prefs().getString("git_email", "termide@localhost")));
        }
        final GitRepo r = repo;
        new Thread(() -> {
            GitRunner.Result res = r.init();
            ui(() -> {
                host.toast(res.ok() ? "已初始化仓库" : "初始化失败：" + res.message());
                refresh();
            });
        }, "git-init").start();
    }

    private void showCommitDialog() {
        if (repo == null) {
            host.toast("先初始化仓库");
            return;
        }
        int staged = 0;
        int unstaged = 0;
        for (Object o : rows) {
            if (o instanceof GitChange) {
                if (((GitChange) o).staged) staged++;
                else unstaged++;
            }
        }
        if (staged == 0 && unstaged == 0) {
            host.toast("没有需要提交的改动");
            return;
        }

        LinearLayout box = new LinearLayout(getContext());
        box.setOrientation(VERTICAL);
        box.setPadding(Theme.dp(getContext(), 18), Theme.dp(getContext(), 4),
                Theme.dp(getContext(), 18), 0);

        EditText et = new EditText(getContext());
        et.setHint("提交信息");
        et.setTextColor(Theme.TEXT);
        et.setHintTextColor(Theme.TEXT_FAINT);
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        et.setMinLines(2);
        et.setMaxLines(5);
        box.addView(et, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView info = new TextView(getContext());
        info.setTextSize(10.5f);
        info.setTextColor(Theme.TEXT_FAINT);
        String tip = staged + " 个文件已暂存";
        if (unstaged > 0) tip += "，另有 " + unstaged + " 个未暂存（提交时会自动全部暂存）";
        info.setText(tip);
        info.setPadding(0, Theme.dp(getContext(), 6), 0, 0);
        box.addView(info);

        new AlertDialog.Builder(getContext())
                .setTitle("提交到 " + (branch.isEmpty() ? "当前分支" : branch))
                .setView(box)
                .setPositiveButton("提交", (d, w) -> {
                    String msg = et.getText().toString().trim();
                    if (msg.isEmpty()) {
                        host.toast("提交信息不能为空");
                        return;
                    }
                    doCommit(msg);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void doCommit(String msg) {
        final GitRepo r = repo;
        new Thread(() -> {
            GitRunner.Result add = r.addAll();
            if (!add.ok()) {
                ui(() -> host.toast("暂存失败：" + add.message()));
                return;
            }
            GitRunner.Result res = r.commit(msg);
            ui(() -> {
                if (res.ok()) {
                    host.toast("已提交：" + firstLine(res.out));
                } else {
                    host.toast("提交失败：" + firstLine(res.message()));
                }
                refresh();
            });
        }, "git-commit").start();
    }

    private static String firstLine(String s) {
        if (s == null) return "";
        int i = s.indexOf('\n');
        return i < 0 ? s : s.substring(0, i);
    }

    private void showChangeMenu(GitChange c) {
        String[] items = c.staged
                ? new String[]{"取消暂存", "查看差异", "复制路径"}
                : new String[]{"暂存此文件", "丢弃更改", "查看差异", "复制路径"};

        new AlertDialog.Builder(getContext())
                .setTitle(c.name() + "   " + GitChange.labelOf(c.code))
                .setItems(items, (d, w) -> {
                    if (c.staged) {
                        if (w == 0) runAndRefresh(() -> repo.unstage(c.path), "已取消暂存");
                        else if (w == 1) host.openDiff(c);
                        else copy(c.path);
                    } else {
                        if (w == 0) runAndRefresh(() -> repo.add(c.path), "已暂存 " + c.name());
                        else if (w == 1) confirmDiscard(c);
                        else if (w == 2) host.openDiff(c);
                        else copy(c.path);
                    }
                })
                .show();
    }

    private void confirmDiscard(GitChange c) {
        new AlertDialog.Builder(getContext())
                .setTitle("丢弃更改？")
                .setMessage(c.path + "\n\n修改会直接丢失，无法撤销。")
                .setPositiveButton("丢弃", (d, w) -> new Thread(() -> {
                    if (c.code == '?') {
                        /* 未跟踪文件：git 没有「丢弃」的概念，直接删 */
                        File f = new File(repo.root(), c.path);
                        boolean ok;
                        try {
                            com.apkbuilder.studio.Fs.deleteTree(f);
                            ok = true;
                        } catch (Exception e) {
                            ok = false;
                        }
                        final boolean done = ok;
                        ui(() -> {
                            host.toast(done ? "已删除 " + c.name() : "删除失败");
                            refresh();
                        });
                        return;
                    }
                    GitRunner.Result res = repo.checkoutFile(c.path);
                    ui(() -> {
                        host.toast(res.ok() ? "已丢弃 " + c.name() : "丢弃失败：" + res.message());
                        refresh();
                    });
                }, "git-discard").start())
                .setNegativeButton("取消", null)
                .show();
    }

    private interface Cmd {
        GitRunner.Result run();
    }

    private void runAndRefresh(Cmd cmd, String okMsg) {
        if (repo == null) return;
        new Thread(() -> {
            GitRunner.Result res = cmd.run();
            ui(() -> {
                host.toast(res.ok() ? okMsg : "失败：" + firstLine(res.message()));
                refresh();
            });
        }, "git-cmd").start();
    }

    private void copy(String s) {
        android.content.ClipboardManager cm = (android.content.ClipboardManager)
                getContext().getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(android.content.ClipData.newPlainText("path", s));
            host.toast("路径已复制");
        }
    }

    /** 后台线程往主线程抛 UI 更新；View.post 在未 attach 时会进 RunQueue，不可靠 */
    private void ui(Runnable r) {
        main.post(r);
    }

    /* ---------------- 分支菜单 ---------------- */

    private void showBranchMenu() {
        if (repo == null) {
            showMoreMenu();
            return;
        }
        String[] items = {"切换分支…", "新建分支…", "删除分支…", "远程 origin…", "刷新"};
        new AlertDialog.Builder(getContext())
                .setTitle("Git · " + (branch.isEmpty() ? "无分支" : branch))
                .setItems(items, (d, w) -> {
                    switch (w) {
                        case 0:
                            pickBranch();
                            break;
                        case 1:
                            inputBranch();
                            break;
                        case 2:
                            deleteBranch();
                            break;
                        case 3:
                            editRemote();
                            break;
                        default:
                            refresh();
                            break;
                    }
                })
                .show();
    }

    private void pickBranch() {
        final GitRepo r = repo;
        new Thread(() -> {
            List<String> bs = r.branches();
            ui(() -> {
                if (bs.isEmpty()) {
                    host.toast("还没有分支（先提交一次）");
                    return;
                }
                new AlertDialog.Builder(getContext())
                        .setTitle("切换分支")
                        .setItems(bs.toArray(new String[0]), (d, w) -> {
                            String target = bs.get(w);
                            if (target.equals(branch)) return;
                            new Thread(() -> {
                                GitRunner.Result res = r.checkout(target);
                                ui(() -> {
                                    host.toast(res.ok() ? "已切换到 " + target
                                            : "切换失败：" + firstLine(res.message()));
                                    refresh();
                                });
                            }, "git-checkout").start();
                        })
                        .show();
            });
        }, "git-branches").start();
    }

    private void inputBranch() {
        EditText et = dialogInput("分支名，如 feature/ui");
        new AlertDialog.Builder(getContext())
                .setTitle("新建分支并切换")
                .setView(et)
                .setPositiveButton("创建", (d, w) -> {
                    String name = et.getText().toString().trim();
                    if (name.isEmpty()) return;
                    final GitRepo r = repo;
                    new Thread(() -> {
                        GitRunner.Result res = r.createBranch(name);
                        ui(() -> {
                            host.toast(res.ok() ? "已创建 " + name
                                    : "创建失败：" + firstLine(res.message()));
                            refresh();
                        });
                    }, "git-newbranch").start();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void deleteBranch() {
        final GitRepo r = repo;
        new Thread(() -> {
            List<String> bs = r.branches();
            bs.remove(branch);
            ui(() -> {
                if (bs.isEmpty()) {
                    host.toast("没有可删除的其他分支");
                    return;
                }
                new AlertDialog.Builder(getContext())
                        .setTitle("删除分支")
                        .setItems(bs.toArray(new String[0]), (d, w) -> {
                            String target = bs.get(w);
                            new Thread(() -> {
                                GitRunner.Result res = r.deleteBranch(target);
                                ui(() -> {
                                    host.toast(res.ok() ? "已删除 " + target
                                            : "删除失败：" + firstLine(res.message()));
                                    refresh();
                                });
                            }, "git-delbranch").start();
                        })
                        .show();
            });
        }, "git-branches2").start();
    }

    private void editRemote() {
        final GitRepo r = repo;
        EditText et = dialogInput("https:// 或 git:// 地址");
        new Thread(() -> {
            String cur = r.remote();
            ui(() -> {
                et.setText(cur);
                new AlertDialog.Builder(getContext())
                        .setTitle("远程 origin")
                        .setMessage("支持 https://、git:// 和本地路径。"
                                + "私有仓库的账号密码（或 token）请在终端里 git clone 时输入一次，"
                                + "面板只负责记 origin。")
                        .setView(et)
                        .setPositiveButton("保存", (d, w) -> {
                            String url = et.getText().toString().trim();
                            new Thread(() -> {
                                GitRunner.Result res = r.setRemote(url);
                                ui(() -> {
                                    host.toast(res.ok() ? "已保存" : "失败：" + res.message());
                                    refresh();
                                });
                            }, "git-remote").start();
                        })
                        .setNegativeButton("取消", null)
                        .show();
            });
        }, "git-remote-get").start();
    }

    private void showMoreMenu() {
        String[] items = {"刷新", "初始化仓库", "提交…", "在终端里打开仓库", "Git 用户信息…"};
        new AlertDialog.Builder(getContext())
                .setItems(items, (d, w) -> {
                    switch (w) {
                        case 0:
                            refresh();
                            break;
                        case 1:
                            initRepo();
                            break;
                        case 2:
                            showCommitDialog();
                            break;
                        case 3:
                            if (repo != null) host.openInTerminal(repo.root());
                            break;
                        default:
                            editIdentity();
                            break;
                    }
                })
                .show();
    }

    private void editIdentity() {
        EditText et = dialogInput("user.name");
        et.setText(prefs().getString("git_user", "TermIDE"));
        new AlertDialog.Builder(getContext())
                .setTitle("提交者名字")
                .setView(et)
                .setPositiveButton("下一步", (d, w) -> {
                    final String name = et.getText().toString().trim();
                    EditText et2 = dialogInput("user.email");
                    et2.setText(prefs().getString("git_email", "termide@localhost"));
                    new AlertDialog.Builder(getContext())
                            .setTitle("提交者邮箱")
                            .setView(et2)
                            .setPositiveButton("保存", (d2, w2) -> {
                                prefs().edit()
                                        .putString("git_user", name.isEmpty() ? "TermIDE" : name)
                                        .putString("git_email",
                                                et2.getText().toString().trim().isEmpty()
                                                        ? "termide@localhost"
                                                        : et2.getText().toString().trim())
                                        .apply();
                                host.toast("已保存");
                                refresh();
                            })
                            .setNegativeButton("取消", null)
                            .show();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private EditText dialogInput(String hint) {
        EditText et = new EditText(getContext());
        et.setHint(hint);
        et.setTextColor(Theme.TEXT);
        et.setHintTextColor(Theme.TEXT_FAINT);
        et.setSingleLine(true);
        et.setPadding(Theme.dp(getContext(), 20), Theme.dp(getContext(), 8),
                Theme.dp(getContext(), 20), Theme.dp(getContext(), 8));
        return et;
    }

    private void showCommitDetail(GitCommit c) {
        new AlertDialog.Builder(getContext())
                .setTitle(c.hash)
                .setMessage(c.subject + "\n\n" + c.author + " · " + c.time)
                .setPositiveButton("关闭", null)
                .show();
    }

    /* ============================ 小部件 ============================ */

    /** 「提交」用文字按钮：一个 ✓ 图标在手机上太不显眼，找不到入口 */
    private View commitButton() {
        TextView b = new TextView(getContext());
        b.setText("提交");
        b.setTextSize(10.5f);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setTextColor(0xFF0F1113);
        b.setGravity(Gravity.CENTER);
        b.setIncludeFontPadding(false);
        b.setPadding(Theme.dp(getContext(), 10), 0, Theme.dp(getContext(), 10), 0);

        android.graphics.drawable.GradientDrawable bg =
                new android.graphics.drawable.GradientDrawable();
        bg.setColor(Theme.OK_BRIGHT);
        bg.setCornerRadius(Theme.dpf(getContext(), 5));
        b.setBackground(bg);
        b.setOnClickListener(v -> showCommitDialog());

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, Theme.dp(getContext(), 22));
        lp.rightMargin = Theme.dp(getContext(), 4);
        b.setLayoutParams(lp);
        return b;
    }

    private View iconBtn(int icon, String desc, View.OnClickListener l) {        FrameLayout box = new FrameLayout(getContext());
        box.setContentDescription(desc);
        ToolIcon ic = new ToolIcon(getContext(), icon, 13);
        box.addView(ic, new FrameLayout.LayoutParams(
                Theme.dp(getContext(), 13), Theme.dp(getContext(), 13), Gravity.CENTER));
        box.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                Theme.dp(getContext(), 28), Theme.dp(getContext(), 28));
        box.setLayoutParams(lp);
        return box;
    }

    /** 工具窗口里的小标签：选中时文字变亮 + 底部 2dp 蓝线 */
    private final class Tab extends LinearLayout {
        private final String base;
        private final TextView label;
        private final Paint barPaint = new Paint();
        private boolean active;
        private int count = -1;

        Tab(Context c, String text) {
            super(c);
            base = text;
            setOrientation(VERTICAL);
            setClickable(true);
            setPadding(Theme.dp(c, 8), 0, Theme.dp(c, 8), 0);
            barPaint.setColor(Theme.ACCENT);

            label = new TextView(c);
            label.setTextSize(10.5f);
            label.setTextColor(Theme.TEXT_DIM);
            label.setSingleLine(true);
            label.setIncludeFontPadding(false);
            label.setText(base);
            addView(label, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, 0, 1f));
        }

        void setCount(int n) {
            count = n;
            label.setText(base + " " + n);
        }

        /** 列表为空时把数字去掉，只留标题 */
        void setCountVisible(boolean v) {
            if (v) {
                if (count >= 0) label.setText(base + " " + count);
            } else {
                count = -1;
                label.setText(base);
            }
        }

        void setActive(boolean active) {
            this.active = active;
            label.setTextColor(active ? Theme.TEXT : Theme.TEXT_DIM);
            label.setTypeface(active ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            invalidate();
        }

        /* 同 MainActivity.ToolTab：下划线画出来，别用 MATCH_PARENT 子 View 撑宽度 */
        @Override
        protected void dispatchDraw(Canvas canvas) {
            super.dispatchDraw(canvas);
            if (!active) return;
            int h = Theme.dp(getContext(), 2);
            canvas.drawRect(0, getHeight() - h, getWidth(), getHeight(), barPaint);
        }
    }

    /* ============================ 列表 ============================ */

    private final class ChangeAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return rows.size();
        }

        @Override
        public Object getItem(int i) {
            return rows.get(i);
        }

        @Override
        public long getItemId(int i) {
            return i;
        }

        @Override
        public boolean isEnabled(int position) {
            return rows.get(position) instanceof GitChange;
        }

        @Override
        public View getView(int pos, View convert, ViewGroup parent) {
            Row r = convert instanceof Row ? (Row) convert : new Row(getContext());
            Object o = rows.get(pos);
            if (o instanceof GitChange) r.bindChange((GitChange) o);
            else r.bindHeader(String.valueOf(o));
            return r;
        }
    }

    private final class LogAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return commits.size();
        }

        @Override
        public Object getItem(int i) {
            return commits.get(i);
        }

        @Override
        public long getItemId(int i) {
            return i;
        }

        @Override
        public View getView(int pos, View convert, ViewGroup parent) {
            LogRow r = convert instanceof LogRow ? (LogRow) convert : new LogRow(getContext());
            r.bind(commits.get(pos));
            return r;
        }
    }

    /** 分组标题 / 变更行共用一块画布，和文件树一样的画法 */
    private final class Row extends View {
        private final float d;
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final TextPaint small = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final TextPaint badge = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();

        private String header;
        private GitChange change;

        Row(Context c) {
            super(c);
            d = c.getResources().getDisplayMetrics().density;
            setLayoutParams(new AbsListView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Theme.dp(c, 34)));

            text.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12.5f,
                    c.getResources().getDisplayMetrics()));
            text.setTypeface(Typeface.DEFAULT);

            small.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 10f,
                    c.getResources().getDisplayMetrics()));

            badge.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 8.5f,
                    c.getResources().getDisplayMetrics()));
            badge.setTypeface(Typeface.DEFAULT_BOLD);
            badge.setTextAlign(Paint.Align.CENTER);
        }

        void bindHeader(String h) {
            header = h;
            change = null;
            setLayoutParams(new AbsListView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Theme.dp(getContext(), 24)));
            invalidate();
        }

        void bindChange(GitChange c) {
            header = null;
            change = c;
            setLayoutParams(new AbsListView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Theme.dp(getContext(), 34)));
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float cy = getHeight() / 2f;

            if (header != null) {
                small.setColor(Theme.TEXT_FAINT);
                small.setTypeface(Typeface.DEFAULT_BOLD);
                canvas.drawText(header, dpf(12), baseline(small, cy), small);
                return;
            }
            if (change == null) return;

            float x = dpf(10);
            float size = dpf(14);
            rect.set(x, cy - size / 2f, x + size, cy + size / 2f);
            fill.setStyle(Paint.Style.FILL);
            fill.setColor(GitChange.colorOf(change.code));
            canvas.drawRoundRect(rect, dpf(2.5f), dpf(2.5f), fill);

            badge.setColor(0xFF14161A);
            canvas.drawText(String.valueOf(change.code), x + size / 2f,
                    baseline(badge, cy), badge);

            float tx = x + size + dpf(8);
            String name = change.name();
            String dir = change.dir();

            text.setColor(change.staged ? Theme.TEXT : 0xFFC9CCD3);
            float nameW = text.measureText(name);
            float avail = w - tx - dpf(10);
            CharSequence shown = TextUtils.ellipsize(name, text,
                    Math.max(0, avail - (dir.isEmpty() ? 0 : dpf(6))), TextUtils.TruncateAt.MIDDLE);
            canvas.drawText(shown, 0, shown.length(), tx, baseline(text, cy), text);

            if (!dir.isEmpty()) {
                float dx = tx + nameW + dpf(6);
                if (dx < w - dpf(20)) {
                    small.setColor(Theme.TEXT_FAINT);
                    small.setTypeface(Typeface.DEFAULT);
                    CharSequence ds = TextUtils.ellipsize(dir, small, w - dx - dpf(8),
                            TextUtils.TruncateAt.START);
                    canvas.drawText(ds, 0, ds.length(), dx, baseline(small, cy), small);
                }
            }
        }

        private float baseline(Paint p, float cy) {
            Paint.FontMetrics fm = p.getFontMetrics();
            return cy - (fm.ascent + fm.descent) / 2f;
        }

        private float dpf(float v) {
            return v * d;
        }
    }

    /** 日志行：标题 + hash/作者/时间 */
    private final class LogRow extends View {
        private final float d;
        private final TextPaint title = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final TextPaint meta = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private GitCommit commit;

        LogRow(Context c) {
            super(c);
            d = c.getResources().getDisplayMetrics().density;
            setLayoutParams(new AbsListView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Theme.dp(c, 46)));
            title.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12.5f,
                    c.getResources().getDisplayMetrics()));
            meta.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 9.5f,
                    c.getResources().getDisplayMetrics()));
            meta.setTypeface(Typeface.MONOSPACE);
        }

        void bind(GitCommit c) {
            commit = c;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            if (commit == null) return;
            float w = getWidth();
            float x = dpf(12);

            title.setColor(Theme.TEXT);
            CharSequence s = TextUtils.ellipsize(commit.subject, title, w - x - dpf(12),
                    TextUtils.TruncateAt.END);
            canvas.drawText(s, 0, s.length(), x, dpf(19), title);

            meta.setColor(Theme.TEXT_FAINT);
            String m = commit.hash + "  " + commit.author + "  " + commit.time;
            CharSequence ms = TextUtils.ellipsize(m, meta, w - x - dpf(12),
                    TextUtils.TruncateAt.END);
            canvas.drawText(ms, 0, ms.length(), x, dpf(35), meta);
        }

        private float dpf(float v) {
            return v * d;
        }
    }
}
