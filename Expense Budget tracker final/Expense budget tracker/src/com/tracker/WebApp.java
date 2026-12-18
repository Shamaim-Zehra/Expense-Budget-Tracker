package com.tracker;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.*;

// Web version: the browser shows HTML + CSS, ALL the logic runs here in Java.
public class WebApp {

    static Map<String, ExpenseManager> managers = new HashMap<>();   // one manager for every user

    public static void main(String[] args) throws IOException {
        HttpServer server;
        try {
            server = HttpServer.create(new InetSocketAddress(8080), 0);
        } catch (java.net.BindException e) {
            // another copy of the app is still running and holding port 8080
            System.out.println("Port 8080 is already in use. Close the other running copy of this app and try again.");
            return;
        }
        server.createContext("/", WebApp::handle);
        server.start();
        System.out.println("Server started. Open http://localhost:8080 in your browser");
        openBrowser("http://localhost:8080");
    }

    // opens the default browser for you (if it can't, just open the link by hand)
    static void openBrowser(String url) {
        try {
            if (java.awt.Desktop.isDesktopSupported() && java.awt.Desktop.getDesktop().isSupported(java.awt.Desktop.Action.BROWSE))
                java.awt.Desktop.getDesktop().browse(java.net.URI.create(url));
        } catch (Throwable ignored) { }
    }

    // finds style.css no matter which folder the program was started from
    static Path findCss() {
        List<Path> tries = new ArrayList<>();
        tries.add(Path.of("style.css"));                                   // started inside the project folder
        tries.add(Path.of("Expense budget tracker", "style.css"));         // started from the folder above it
        try {
            // next to the compiled classes (out/ or bin/): the css sits one level up, in the project folder
            Path classes = Path.of(WebApp.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toAbsolutePath();
            tries.add(classes.resolve("style.css"));
            tries.add(classes.resolveSibling("style.css"));
            if (classes.getParent() != null && classes.getParent().getParent() != null)
                tries.add(classes.getParent().getParent().resolve("style.css"));
        } catch (Exception ignored) { }
        for (Path t : tries) if (Files.isRegularFile(t)) return t;
        return null;
    }

    // every request comes here, we look at the path and decide which page to show
    static void handle(HttpExchange ex) throws IOException {
        try {
            String path = ex.getRequestURI().getPath();
            boolean post = ex.getRequestMethod().equals("POST");
            Map<String, String> q = parse(ex.getRequestURI().getRawQuery());
            Map<String, String> f = post ? parse(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)) : new HashMap<>();

            if (path.equals("/style.css")) {
                Path css = findCss();
                if (css == null) send(ex, 404, "text/plain", "style.css not found");
                else send(ex, 200, "text/css", Files.readString(css, StandardCharsets.UTF_8));
                return;
            }

            if (path.equals("/login")) {
                String u = f.getOrDefault("user", "").trim();
                String p = f.getOrDefault("pass", "");
                if (!post) {
                    send(ex, "text/html", loginPage(q));
                } else if (u.isEmpty() || p.isEmpty()) {
                    go(ex, "/login?m=" + enc("Please enter username and password"));
                } else {
                    ExpenseManager m = managers.get(u);
                    if (m == null) { m = new ExpenseManager(u); m.load(); managers.put(u, m); }

                    if (m.getPassword() == null) {
                        m.setPassword(p);
                    } else if (!m.getPassword().equals(p)) {
                        go(ex, "/login?m=" + enc("Incorrect password for " + u));
                        return;
                    }
                    ex.getResponseHeaders().add("Set-Cookie", "user=" + enc(u) + "; Path=/");
                    go(ex, "/dashboard");
                }
                return;
            }

            String user = cookieUser(ex);
            if (user == null) { go(ex, "/login"); return; }
            if (path.equals("/logout")) {
                ex.getResponseHeaders().add("Set-Cookie", "user=; Path=/; Max-Age=0");
                go(ex, "/login");
                return;
            }
            ExpenseManager m = managers.get(user);
            if (m == null) { m = new ExpenseManager(user); m.load(); managers.put(user, m); }
            if (m.getBudget() <= 0 && !path.equals("/setup")) { go(ex, "/setup"); return; }

            switch (path) {
                case "/setup":
                    if (!post) send(ex, "text/html", setupPage(q));
                    else { String err = saveBudget(m, f.get("budget")); go(ex, err == null ? "/dashboard" : "/setup?m=" + enc(err)); }
                    break;
                case "/dashboard": send(ex, "text/html", layout(user, "dashboard", dashboard(m))); break;
                case "/expenses":  send(ex, "text/html", layout(user, "expenses", expensesPage(m, q))); break;
                case "/budget":
                    if (!post) send(ex, "text/html", layout(user, "budget", budgetPage(m, q)));
                    else { String err = saveBudget(m, f.get("budget")); go(ex, "/budget?" + (err == null ? "t=ok&m=" + enc("Budget saved") : "m=" + enc(err))); }
                    break;
                case "/activity":  send(ex, "text/html", layout(user, "activity", activityPage(m, q))); break;
                case "/expenses/add": case "/expenses/update": case "/expenses/delete": case "/expenses/undo":
                    expenseAction(ex, m, path, f); break;
                case "/activity/add": case "/activity/pay": case "/activity/undo":
                    activityAction(ex, m, path, f); break;
                default: go(ex, "/dashboard");
            }
        } catch (Exception e) {
            e.printStackTrace();
            send(ex, "text/plain", "Error: " + e);
        }
    }

    // ---------- actions (forms that change data) ----------

    static void expenseAction(HttpExchange ex, ExpenseManager m, String path, Map<String, String> f) throws IOException {
        String msg = "", type = "err";
        Expense selected = pick(m, f.get("sel"));
        try {
            if (path.equals("/expenses/undo")) {
                String r = m.undoLast();
                msg = r == null ? "Nothing to undo" : r;
                type = r == null ? "err" : "ok";
            } else if (path.equals("/expenses/add")) {
                m.addExpense(readExpense(m, f));
                if (m.getBudget() > 0 && m.getTotal() > m.getBudget()) {
                    msg = "Budget exceeded! You have spent " + ExpenseManager.money(m.getTotal()) + " out of " + ExpenseManager.money(m.getBudget());
                    type = "warn";
                }
            } else if (selected == null) {
                msg = "Select a row first";
            } else if (path.equals("/expenses/update")) {
                m.updateExpense(selected, readExpense(m, f));
            } else {
                m.removeExpense(selected);   // goes to the deleted stack, Undo can bring it back
            }
        } catch (IllegalArgumentException e) {
            msg = e.getMessage();
        }
        go(ex, "/expenses?t=" + type + "&m=" + enc(msg));
    }

    static void activityAction(HttpExchange ex, ExpenseManager m, String path, Map<String, String> f) throws IOException {
        String msg = "";
        try {
            if (path.equals("/activity/add")) m.addBill(readExpense(m, f));          // enqueue
            else if (path.equals("/activity/pay")) { if (m.payNextBill() == null) msg = "No pending reminders"; }   // dequeue
            else m.undoLast();
        } catch (IllegalArgumentException e) {
            msg = e.getMessage();
        }
        go(ex, "/activity?m=" + enc(msg));
    }

    // reads and checks the form, throws a message if something is wrong
    static Expense readExpense(ExpenseManager m, Map<String, String> f) {
        String title = f.getOrDefault("title", "").trim();
        String amountText = f.getOrDefault("amount", "").trim();
        String category = f.getOrDefault("category", "").trim();
        String date = f.getOrDefault("date", "");
        if (title.isEmpty() || amountText.isEmpty() || category.isEmpty() || date.isEmpty())
            throw new IllegalArgumentException("Please fill all fields");
        // "Other" means the user types their own category name
        if (category.equals(ExpenseManager.OTHER)) {
            category = m.cleanCategory(f.getOrDefault("customCategory", ""));
            if (category.isEmpty()) throw new IllegalArgumentException("Please type your own category name");
            if (category.equalsIgnoreCase(ExpenseManager.OTHER)) throw new IllegalArgumentException("Type a name for your category instead of \"Other\"");
        }
        double amount;
        try { amount = Double.parseDouble(amountText); }
        catch (NumberFormatException e) { throw new IllegalArgumentException("Amount must be a number"); }
        if (amount <= 0) throw new IllegalArgumentException("Amount must be greater than 0");
        return new Expense(title, amount, category, LocalDate.parse(date));
    }

    static String saveBudget(ExpenseManager m, String text) {
        try {
            double v = Double.parseDouble(text.trim());
            if (v <= 0) return "Budget must be greater than 0";
            m.setBudget(v);
            return null;
        } catch (Exception e) {
            return "Enter a valid number";
        }
    }

    // the selected row is given by its position in the list
    static Expense pick(ExpenseManager m, String s) {
        try {
            int i = Integer.parseInt(s);
            return (i >= 0 && i < m.getExpenses().size()) ? m.getExpenses().get(i) : null;
        } catch (Exception e) {
            return null;
        }
    }

    // ---------- pages ----------

    static String loginPage(Map<String, String> q) {
        return head("Login") + "<div class='center dark'><div class='login'><form method='post' action='/login'>"
            + "<div class='eyebrow'>EXPENSE TRACKER</div><h1>Spend smart,<br>Save more.</h1>"
            + "<input name='user' placeholder='Username'><input name='pass' type='password' placeholder='Password'>"
            + flash(q) + "<button class='primary'>LOGIN</button></form>"
            + "<svg viewBox='0 0 320 300'><rect x='40' y='115' width='240' height='150' rx='17' fill='#6c5ce7'/><rect x='40' y='98' width='190' height='62' rx='14' fill='#8b7cf0'/>"
            + "<rect x='212' y='170' width='92' height='56' rx='11' fill='#4b3fc0'/><circle cx='240' cy='198' r='9' fill='#fdcb6e'/>"
            + "<circle cx='95' cy='52' r='28' fill='#fdcb6e'/><circle cx='180' cy='30' r='20' fill='#00cec9'/><circle cx='255' cy='66' r='17' fill='#fd79a8'/></svg>"
            + "</div></div></body></html>";
    }

    static String setupPage(Map<String, String> q) {
        return head("Budget") + "<div class='center'><form class='card narrow' method='post' action='/setup'>"
            + "<h2>Set your budget first</h2><div>Enter your monthly budget before adding expenses</div>"
            + "<input name='budget' placeholder='Monthly budget (e.g. 20000)'>" + flash(q) + "<button class='primary'>CONTINUE</button></form></div></body></html>";
    }

    // sidebar + the page content
    static String layout(String user, String active, String body) {
        String[][] nav = {{"dashboard", "Dashboard"}, {"expenses", "Expenses"}, {"activity", "Reminders &amp; History"}, {"budget", "Budget"}};
        StringBuilder sb = new StringBuilder(head("Expense Tracker"));
        sb.append("<div class='shell'><aside class='side'><div class='logo'>ExpenseTracker</div>");
        for (String[] n : nav)
            sb.append("<a class='nav").append(n[0].equals(active) ? " active" : "").append("' href='/").append(n[0]).append("'>").append(n[1]).append("</a>");
        sb.append("<div class='hint'>Signed in as ").append(h(user)).append("</div><a class='btn' href='/logout'>Logout</a></aside><main>")
          .append(body).append("</main></div></body></html>");
        return sb.toString();
    }

    static String dashboard(ExpenseManager m) {
        double total = m.getTotal(), budget = m.getBudget(), left = budget - total;
        double ratio = budget > 0 ? total / budget : 0;
        List<Expense> top = m.getTopExpenses(5);   // priority queue
        String ring = ratio >= 1 ? "#ff6b6b" : ratio >= 0.8 ? "#fdcb6e" : "#6c5ce7";

        List<String> cats = m.getChartCategories();   // ready-made + the user's own categories
        double max = 1;
        for (String c : cats) max = Math.max(max, m.getCategoryTotal(c));
        String[] colors = {"#6c5ce7", "#00cec9", "#fdcb6e", "#fd79a8", "#74b9ff", "#a29bfe"};
        StringBuilder bars = new StringBuilder(), names = new StringBuilder();
        int i = 0;
        for (String c : cats) {
            double v = m.getCategoryTotal(c);
            bars.append("<div class='bar'><span>").append(v > 0 ? ExpenseManager.money(v) : "").append("</span><i style='height:")
                .append(v / max * 85).append("%;background:").append(colors[i++ % colors.length]).append("'></i></div>");
            names.append("<span>").append(h(c)).append("</span>");
        }

        StringBuilder sb = new StringBuilder("<h1 class='page-title'>Dashboard</h1><div class='stats'>");
        sb.append(stat("Total spent", ExpenseManager.money(total), "#6c5ce7", ""))
          .append(left < 0
              ? stat("Budget left", ExpenseManager.money(0), "#ff6b6b", "red", "You have exceeded your budget by " + ExpenseManager.money(-left))
              : stat("Budget left", ExpenseManager.money(left), "#00cec9", "", ""))
          .append(stat("Top expense", top.isEmpty() ? "-" : ExpenseManager.money(top.get(0).getAmount()), "#fdcb6e", ""))
          .append(stat("Entries", String.valueOf(m.getExpenses().size()), "#fd79a8", "")).append("</div>");
        sb.append("<div class='charts'><div class='card'><div class='section-title'>Spending by category</div><div class='bars'>").append(bars)
          .append("</div><div class='names'>").append(names).append("</div></div>")
          .append("<div class='card ringcard'><div class='section-title'>Budget used</div><div class='ring' style='background:conic-gradient(")
          .append(ring).append(" ").append(Math.min(ratio, 1) * 360).append("deg,#262b45 0)'><b>").append(Math.round(ratio * 100)).append("%</b></div>")
          .append("<div>").append(ExpenseManager.money(total)).append(" of ").append(ExpenseManager.money(budget)).append("</div>");
        if (ratio >= 1) sb.append("<div class='error'>Budget exceeded by ").append(ExpenseManager.money(total - budget)).append("</div>");
        else if (ratio >= 0.8) sb.append("<div class='warn'>Careful, over 80% used</div>");
        sb.append("</div></div><div class='card'><div class='section-title'>Top 5 expenses</div>");
        if (top.isEmpty()) sb.append("No expenses yet.");
        int rank = 1;
        for (Expense e : top) sb.append(item(String.valueOf(rank++), true, e.getTitle() + " (" + e.getCategory() + ")", e.getAmount()));
        return sb.append("</div>").toString();
    }

    static String expensesPage(ExpenseManager m, Map<String, String> q) {
        String search = q.getOrDefault("q", "").trim(), sort = q.getOrDefault("sort", "added");
        Expense sel = pick(m, q.get("sel"));
        List<Expense> list = new ArrayList<>();

        if (search.isEmpty()) {
            list.addAll(m.getExpenses());
        } else {
            try {
                list.addAll(m.findByAmount(Double.parseDouble(search)));   // a number: binary search
            } catch (NumberFormatException e) {                            // text: linear search
                String lq = search.toLowerCase();
                for (Expense x : m.getExpenses())
                    if (x.getTitle().toLowerCase().contains(lq) || x.getCategory().toLowerCase().contains(lq)) list.add(x);
            }
        }
        if (sort.equals("stack")) {   // read the history stack from the top, newest first
            List<Expense> ordered = new ArrayList<>();
            for (Expense x : m.getHistory(m.getExpenses().size())) if (list.contains(x)) ordered.add(x);
            list = ordered;
        } else if (sort.equals("high")) ExpenseManager.sortList(list, Comparator.comparingDouble(Expense::getAmount).reversed());
        else if (sort.equals("low")) ExpenseManager.sortList(list, Comparator.comparingDouble(Expense::getAmount));
        else if (sort.equals("new")) ExpenseManager.sortList(list, Comparator.comparing(Expense::getDate).reversed());

        String[][] sorts = {{"added", "Added order"}, {"stack", "Last added first"}, {"high", "Amount: high to low"}, {"low", "Amount: low to high"}, {"new", "Date: newest first"}};
        StringBuilder sb = new StringBuilder("<div class='split'><form class='card form' method='post' action='/expenses/add'><div class='section-title'>Expense entry</div>");
        sb.append("<input type='hidden' name='sel' value='").append(sel == null ? "" : m.getExpenses().indexOf(sel)).append("'>")
          .append("<input name='title' placeholder='Title (e.g. Lunch)' value='").append(sel == null ? "" : h(sel.getTitle())).append("'>")
          .append("<input name='amount' placeholder='Amount' value='").append(sel == null ? "" : String.valueOf(sel.getAmount())).append("'>")
          .append(select("category", sel == null ? "" : sel.getCategory(), m))
          .append("<input type='date' name='date' value='").append(sel == null ? LocalDate.now() : sel.getDate()).append("'>")
          .append(flash(q))
          .append("<div class='row'><button class='primary'>Add</button><button formaction='/expenses/update'>Update</button><button class='danger' formaction='/expenses/delete'>Delete</button></div>")
          .append("<div class='row'><a class='btn' href='/expenses'>Clear</a><button formaction='/expenses/undo'>Undo</button></div></form>");

        // top row: title + search box (the chosen sort is kept in a hidden field)
        sb.append("<div class='tablebox'><div class='tools'><h1 class='page-title grow'>All expenses</h1><form method='get' action='/expenses'>")
          .append("<input type='hidden' name='sort' value='").append(sort).append("'>")
          .append("<input name='q' placeholder='Search title, category or amount...' value='").append(h(search)).append("'><button class='primary'>Search</button></form></div>");
        // second row: result count + sort menu (a <details> menu, every option is a link, so no JavaScript is needed)
        String current = sorts[0][1];
        for (String[] s : sorts) if (s[0].equals(sort)) current = s[1];
        sb.append("<div class='subbar'><span>Showing ").append(list.size()).append(" of ").append(m.getExpenses().size()).append("</span>")
          .append("<details class='dd'><summary>Sort by: ").append(current).append("</summary><div class='menu'>");
        for (String[] s : sorts)
            sb.append("<a class='").append(s[0].equals(sort) ? "on" : "").append("' href='/expenses?sort=").append(s[0]).append("&q=").append(enc(search)).append("'>").append(s[1]).append("</a>");
        sb.append("</div></details></div>")
          .append("<div class='wrap'><table><thead><tr><th>#</th><th>Title</th><th>Category</th><th>Amount</th><th>Date</th></tr></thead><tbody>");
        int n = 1;
        for (Expense x : list) {
            sb.append("<tr class='").append(x == sel ? "sel" : "").append("'><td>").append(n++).append("</td><td><a href='/expenses?sel=")
              .append(m.getExpenses().indexOf(x)).append("&q=").append(enc(search)).append("&sort=").append(sort).append("'>").append(h(x.getTitle())).append("</a></td><td>")
              .append(h(x.getCategory())).append("</td><td>").append(ExpenseManager.money(x.getAmount())).append("</td><td>").append(x.getDate()).append("</td></tr>");
        }
        return sb.append("</tbody></table></div><div class='hint'>Click a title to edit or delete that expense.</div></div></div>").toString();
    }

    static String activityPage(ExpenseManager m, Map<String, String> q) {
        StringBuilder sb = new StringBuilder("<h1 class='page-title'>Reminders &amp; History</h1><div class='charts'>");
        sb.append("<div class='card'><form class='stack' method='post' action='/activity/add'><div class='section-title'>Upcoming reminders</div>")
          .append("<input name='title' placeholder='Reminder title (e.g. Electricity)'><input name='amount' placeholder='Amount'>")
          .append(select("category", "", m)).append("<input type='date' name='date' value='").append(LocalDate.now().plusDays(7)).append("'>").append(flash(q))
          .append("<div class='row'><button class='primary'>Add reminder</button><button formaction='/activity/pay'>Pay next reminder</button></div></form>");
        List<Expense> bills = m.getBills();   // queue, first in first out
        if (bills.isEmpty()) sb.append("No pending reminders.");
        int n = 1;
        for (Expense b : bills) { sb.append(item(n == 1 ? "NEXT" : String.valueOf(n), n == 1, b.getTitle() + " (due " + b.getDate() + ")", b.getAmount())); n++; }
        sb.append("</div><div class='card'><div class='section-title'>History</div><form method='post' action='/activity/undo'><button>Undo last action</button></form>");
        List<Expense> hist = m.getDeleted(8);   // stack, last deleted on top
        if (hist.isEmpty()) sb.append("No deleted expenses yet.");
        n = 1;
        for (Expense e : hist) { sb.append(item(n == 1 ? "TOP" : String.valueOf(n), n == 1, e.getTitle() + " (" + e.getCategory() + ")", e.getAmount())); n++; }
        return sb.append("</div></div>").toString();
    }

    static String budgetPage(ExpenseManager m, Map<String, String> q) {
        return "<h1 class='page-title'>Budget</h1><form class='card' style='max-width:420px' method='post' action='/budget'>"
            + "<div class='section-title'>Change your monthly budget</div><div>Current budget: " + ExpenseManager.money(m.getBudget()) + "</div>"
            + "<input name='budget' placeholder='New amount (e.g. 20000)'>" + flash(q) + "<div><button class='primary'>Save budget</button></div></form>";
    }

    // ---------- small helpers ----------

    static String stat(String label, String value, String color, String cls) { return stat(label, value, color, cls, ""); }

    // note = small line under the number (used when the budget is exceeded)
    static String stat(String label, String value, String color, String cls, String note) {
        return "<div class='card stat' style='border-color:" + color + "'>" + label + "<b class='" + cls + "'>" + value + "</b>"
            + (note.isEmpty() ? "" : "<span class='note'>" + h(note) + "</span>") + "</div>";
    }

    static String item(String tag, boolean hi, String text, double amount) {
        return "<div class='item'><span class='tag " + (hi ? "warn" : "hint") + "'>" + tag + "</span><span>" + h(text)
            + "</span><span class='grow'></span><span class='white'>" + ExpenseManager.money(amount) + "</span></div>";
    }

    // category list: ready-made ones, the user's own earlier ones, and "Other" at the end.
    // Choosing "Other" shows a text box (pure CSS, see .custom in style.css) where the user types a new category.
    static String select(String name, String selected, ExpenseManager m) {
        List<String> options = new ArrayList<>(Arrays.asList(ExpenseManager.CATEGORIES));
        options.addAll(m.getCustomCategories());
        options.add(ExpenseManager.OTHER);
        StringBuilder sb = new StringBuilder("<select name='" + name + "'><option value=''>Category</option>");
        for (String c : options)
            sb.append("<option value='").append(h(c)).append("'").append(c.equals(selected) ? " selected" : "").append(">").append(h(c)).append("</option>");
        return sb.append("</select><input class='custom' name='customCategory' maxlength='20' placeholder='Type your own category (e.g. Gym)'>").toString();
    }

    // message from ?m=...&t=err|ok|warn
    static String flash(Map<String, String> q) {
        String m = q.getOrDefault("m", "");
        if (m.isEmpty()) return "<div class='error'></div>";
        String t = q.getOrDefault("t", "err");
        return "<div class='" + (t.equals("ok") ? "ok" : t.equals("warn") ? "warn" : "error") + "'>" + h(m) + "</div>";
    }

    static String head(String title) {
        return "<!DOCTYPE html><html><head><meta charset='UTF-8'><meta name='viewport' content='width=device-width, initial-scale=1'><title>"
            + title + "</title><link rel='stylesheet' href='/style.css'></head><body>";
    }

    static String h(String s) { return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("'", "&#39;").replace("\"", "&quot;"); }
    static String enc(String s) { return URLEncoder.encode(s, StandardCharsets.UTF_8); }

    static Map<String, String> parse(String s) {
        Map<String, String> map = new HashMap<>();
        if (s == null || s.isEmpty()) return map;
        for (String pair : s.split("&")) {
            int i = pair.indexOf('=');
            if (i > 0) map.put(URLDecoder.decode(pair.substring(0, i), StandardCharsets.UTF_8), URLDecoder.decode(pair.substring(i + 1), StandardCharsets.UTF_8));
        }
        return map;
    }

    static String cookieUser(HttpExchange ex) {
        String c = ex.getRequestHeaders().getFirst("Cookie");
        if (c == null) return null;
        for (String part : c.split(";")) {
            part = part.trim();
            if (part.startsWith("user=") && part.length() > 5) return URLDecoder.decode(part.substring(5), StandardCharsets.UTF_8);
        }
        return null;
    }

    static void send(HttpExchange ex, String type, String body) throws IOException { send(ex, 200, type, body); }

    static void send(HttpExchange ex, int status, String type, String body) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", type + "; charset=utf-8");
        ex.sendResponseHeaders(status, b.length);
        ex.getResponseBody().write(b);
        ex.close();
    }

    static void go(HttpExchange ex, String url) throws IOException {
        ex.getResponseHeaders().set("Location", url);
        ex.sendResponseHeaders(302, -1);
        ex.close();
    }
}