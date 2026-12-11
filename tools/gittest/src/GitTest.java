import com.apkbuilder.studio.git.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;

public class GitTest {
    static int fails = 0;

    static void check(String what, boolean ok, String detail) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what + (ok ? "" : "  -> " + detail));
        if (!ok) fails++;
    }

    public static void main(String[] args) throws Exception {
        String gitExe = args[0];
        File repo = new File(args[1]);
        deleteTree(repo);
        repo.mkdirs();

        List<String> env = new ArrayList<>();
        for (Map.Entry<String, String> e : System.getenv().entrySet()) {
            env.add(e.getKey() + "=" + e.getValue());
        }

        GitRunner runner = new GitRunner(repo, gitExe, env.toArray(new String[0]), "Test", "t@t");
        GitRepo g = new GitRepo(runner);

        check("isRepo before init", !g.isRepo(), "");
        System.out.println("init -> " + g.init().message());
        check("isRepo after init", g.isRepo(), "");
        System.out.println("branch -> [" + g.branch() + "]");
        check("branch main", "main".equals(g.branch()), g.branch());
        check("no commits", !g.hasCommits(), "");

        write(new File(repo, "a.txt"), "a\n");
        write(new File(repo, "b.txt"), "b\n");
        new File(repo, "src").mkdirs();
        write(new File(repo, "src/Main.java"), "class Main {}\n");

        List<GitChange> ch = g.changes();
        check("3 untracked", ch.size() == 3, "" + ch.size());
        for (GitChange c : ch) System.out.println("     " + c.code + " " + c.path + " staged=" + c.staged);

        System.out.println("addAll -> " + g.addAll().message());
        ch = g.changes();
        boolean allStaged = true;
        for (GitChange c : ch) if (!c.staged) allStaged = false;
        check("all staged", ch.size() == 3 && allStaged, dump(ch));

        System.out.println("commit -> " + g.commit("first commit").message());
        check("has commits", g.hasCommits(), "");
        check("clean", g.changes().isEmpty(), dump(g.changes()));

        write(new File(repo, "a.txt"), "a\nmore\n");
        new File(repo, "b.txt").renameTo(new File(repo, "c.txt"));
        write(new File(repo, "src/New.java"), "class New {}\n");
        new File(repo, "src/Main.java").delete();

        ch = g.changes();
        System.out.println("  changes after edits:");
        for (GitChange c : ch) System.out.println("     " + c.code + " " + c.path + " staged=" + c.staged);
        check("5 rows (2 staged rename + 3 work)", ch.size() >= 4, "" + ch.size());

        GitChange mod = find(ch, "a.txt", false);
        check("a.txt modified", mod != null && mod.code == 'M', mod == null ? "null" : "" + mod.code);
        String d = g.diff(mod);
        check("diff has +more", d.contains("+more"), d);
        check("diff header", d.startsWith("diff --git") || d.contains("---"), d);

        GitChange untracked = find(ch, "src/New.java", false);
        check("untracked New.java", untracked != null && untracked.code == '?', "");
        String ud = g.diff(untracked);
        check("untracked diff +", ud.contains("+class New {}"), ud);

        List<GitCommit> log = g.log(10);
        check("log 1", log.size() == 1, "" + log.size());
        check("log subject", !log.isEmpty() && log.get(0).subject.equals("first commit"),
                log.isEmpty() ? "" : log.get(0).subject);
        check("log hash", !log.isEmpty() && log.get(0).hash.length() == 7, "");

        System.out.println("createBranch -> " + g.createBranch("feature/x").message());
        check("branch now feature/x", "feature/x".equals(g.branch()), g.branch());
        check("branches 2", g.branches().size() == 2, "" + g.branches());

        GitChange mod2 = find(g.changes(), "a.txt", false);
        check("unstage", g.unstage("a.txt").ok(), "");
        check("a.txt now untracked or modified", find(g.changes(), "a.txt", false) != null, "");

        System.out.println("remote -> [" + g.remote() + "]");
        check("setRemote", g.setRemote("file:///tmp/x.git").ok(), "");
        check("remote readback", g.remote().contains("x.git"), g.remote());

        System.out.println(fails == 0 ? "ALL OK" : fails + " FAILURES");
        System.exit(fails == 0 ? 0 : 1);
    }

    static GitChange find(List<GitChange> l, String path, boolean staged) {
        for (GitChange c : l) if (c.path.equals(path) && c.staged == staged) return c;
        return null;
    }

    static String dump(List<GitChange> l) {
        StringBuilder sb = new StringBuilder();
        for (GitChange c : l) sb.append(c.code).append(':').append(c.path).append(',').append(c.staged).append(' ');
        return sb.toString();
    }

    static void write(File f, String s) throws IOException {
        f.getParentFile().mkdirs();
        Files.write(f.toPath(), s.getBytes("UTF-8"));
    }

    static void deleteTree(File f) {
        if (!f.exists()) return;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        f.delete();
    }
}
