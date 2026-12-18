package com.tracker;

import java.io.*;
import java.time.LocalDate;
import java.util.*;

public class ExpenseManager {

    // the ready-made categories; "Other" is not a real category, it only lets the user type their own
    public static final String[] CATEGORIES = {"Food", "Travel", "Bills", "Shopping", "Health"};
    public static final String OTHER = "Other";

    private String fileName;
    private String password = null;   // user's saved password
    private double budget = 0;

    private ArrayList<Expense> list = new ArrayList<Expense>();            // all expenses added in array list
    private Stack<ArrayList<Expense>> undoStack = new Stack<ArrayList<Expense>>();   // for undo
    private Stack<Expense> history = new Stack<Expense>();                 // newest on top (stack)
    private Stack<Expense> deleted = new Stack<Expense>();                 // deleted expenses
    private Queue<Expense> bills = new LinkedList<Expense>();              // reminders, first in first out

    public ExpenseManager(String user) {
        fileName = "expenses_" + user.toLowerCase().replaceAll("[^a-z0-9]", "_") + ".csv";
    }

    public static String money(double v) {
        return String.format(Locale.US, "Rs %,.0f", v);
    }

    public void addExpense(Expense e) {
        undoStack.push(new ArrayList<Expense>(list));   // save the list before changing it
        list.add(e);
        rebuild();
        save();
    }

    public void updateExpense(Expense old, Expense updated) {
        undoStack.push(new ArrayList<Expense>(list));
        int i = list.indexOf(old);
        if (i != -1) list.set(i, updated);
        rebuild();
        save();
    }

    public void removeExpense(Expense e) {
        undoStack.push(new ArrayList<Expense>(list));
        list.remove(e);
        deleted.push(e);
        rebuild();
        save();
    }

    // pop the old list from the stack and use it again
    public String undoLast() {
        if (undoStack.isEmpty()) return null;
        list.clear();
        list.addAll(undoStack.pop());

        // if a deleted expense is back in the list, remove it from deleted
        for (int i = deleted.size() - 1; i >= 0; i--) {
            if (list.contains(deleted.get(i))) deleted.remove(i);
        }
        rebuild();
        save();
        return "Last action undone";
    }

    // refill history from the list
    private void rebuild() {
        history.clear();
        for (Expense e : list) {
            history.push(e);
        }
    }

    public List<Expense> getHistory(int n) {
        List<Expense> result = new ArrayList<Expense>();
        for (int i = history.size() - 1; i >= 0 && result.size() < n; i--) result.add(history.get(i));
        return result;
    }

    public List<Expense> getDeleted(int n) {
        List<Expense> result = new ArrayList<Expense>();
        for (int i = deleted.size() - 1; i >= 0 && result.size() < n; i--) result.add(deleted.get(i));
        return result;
    }

    public double getTotal() {
        double sum = 0;
        for (Expense e : list) sum += e.getAmount();
        return sum;
    }

    public double getCategoryTotal(String category) {
        double sum = 0;
        for (Expense e : list) {
            if (e.getCategory().equals(category)) sum += e.getAmount();
        }
        return sum;
    }

    // categories the user made with "Other" (every different name once, in the order they were added)
    public List<String> getCustomCategories() {
        List<String> result = new ArrayList<String>();
        List<Expense> all = new ArrayList<Expense>(list);
        all.addAll(bills);
        for (Expense e : all) {
            String c = e.getCategory();
            if (c.equalsIgnoreCase(OTHER) || isFixed(c)) continue;
            boolean seen = false;
            for (String r : result) if (r.equalsIgnoreCase(c)) seen = true;
            if (!seen) result.add(c);
        }
        return result;
    }

    // every category that should appear on the dashboard chart
    public List<String> getChartCategories() {
        List<String> result = new ArrayList<String>(Arrays.asList(CATEGORIES));
        result.addAll(getCustomCategories());
        if (getCategoryTotal(OTHER) > 0) result.add(OTHER);   // old data that was saved as plain "Other"
        return result;
    }

    private static boolean isFixed(String c) {
        for (String f : CATEGORIES) if (f.equalsIgnoreCase(c)) return true;
        return false;
    }

    // cleans the name the user typed: no commas (the save file uses them), max 20 letters,
    // and "food" / "FOOD" becomes the existing "Food", "gym" becomes "Gym"
    public String cleanCategory(String typed) {
        String c = typed.replaceAll("[,\\r\\n]+", " ").replaceAll("\\s+", " ").trim();
        if (c.length() > 20) c = c.substring(0, 20).trim();
        if (c.isEmpty()) return c;
        for (String f : CATEGORIES) if (f.equalsIgnoreCase(c)) return f;
        for (String old : getCustomCategories()) if (old.equalsIgnoreCase(c)) return old;
        return Character.toUpperCase(c.charAt(0)) + c.substring(1);
    }

    // biggest n expenses, largest amount comes out first
    public List<Expense> getTopExpenses(int n) {
        PriorityQueue<Expense> pq = new PriorityQueue<Expense>(
            (a, b) -> Double.compare(b.getAmount(), a.getAmount()));
        pq.addAll(list);

        List<Expense> top = new ArrayList<Expense>();
        while (top.size() < n && !pq.isEmpty()) top.add(pq.poll());
        return top;
    }

    // insertion sort
    public static void sortList(List<Expense> list, Comparator<Expense> cmp) {
        for (int i = 1; i < list.size(); i++) {
            Expense key = list.get(i);
            int j = i - 1;
            while (j >= 0 && cmp.compare(list.get(j), key) > 0) {
                list.set(j + 1, list.get(j));
                j--;
            }
            list.set(j + 1, key);
        }
    }

    // binary search on the sorted list
    public List<Expense> findByAmount(double amount) {
        List<Expense> sorted = new ArrayList<Expense>(list);
        sortList(sorted, Comparator.comparingDouble(Expense::getAmount));

        int low = 0, high = sorted.size() - 1, found = -1;
        while (low <= high) {
            int mid = (low + high) / 2;
            double v = sorted.get(mid).getAmount();
            if (v == amount) { found = mid; break; }
            else if (v < amount) low = mid + 1;
            else high = mid - 1;
        }

        List<Expense> result = new ArrayList<Expense>();
        if (found == -1) return result;

        // more expenses can have the same amount, so check both sides
        int start = found, end = found;
        while (start > 0 && sorted.get(start - 1).getAmount() == amount) start--;
        while (end < sorted.size() - 1 && sorted.get(end + 1).getAmount() == amount) end++;
        for (int i = start; i <= end; i++) result.add(sorted.get(i));
        return result;
    }

    public void addBill(Expense reminder) {
        bills.add(reminder);   // goes to the back of the queue
        save();
    }

    // first reminder comes out and becomes a real expense
    public Expense payNextBill() {
        Expense r = bills.poll();
        if (r == null) return null;
        addExpense(new Expense(r.getTitle(), r.getAmount(), r.getCategory(), LocalDate.now()));
        return r;
    }

    public List<Expense> getBills() {
        return new ArrayList<Expense>(bills);
    }

    public double getBudget() {
        return budget;
    }

    public String getPassword() {
        return password;
    }

    public void setPassword(String p) {
        password = p;
        save();
    }

    public void setBudget(double b) {
        budget = b;
        save();
    }

    public ArrayList<Expense> getExpenses() {
        return list;
    }

    // one line per item, special lines start with @
    public void save() {
        try {
            PrintWriter pw = new PrintWriter(new FileWriter(fileName));
            if (password != null) pw.println("@password," + password);
            pw.println("@budget," + budget);
            for (Expense r : bills) pw.println("@bill," + r.toCsv());
            for (Expense d : deleted) pw.println("@deleted," + d.toCsv());
            for (Expense e : list) pw.println(e.toCsv());
            pw.close();
        } catch (IOException ex) {
            System.out.println("Could not save the file: " + ex.getMessage());
        }
    }

    public void load() {
        File f = new File(fileName);
        if (!f.exists()) return;

        try {
            BufferedReader br = new BufferedReader(new FileReader(f));
            String line;
            while ((line = br.readLine()) != null) {
                if (line.isBlank()) continue;

                if (line.startsWith("@password,")) {
                    password = line.substring(10);
                } else if (line.startsWith("@budget,")) {
                    budget = Double.parseDouble(line.substring(8));
                } else if (line.startsWith("@bill,")) {
                    Expense r = Expense.fromCsv(line.substring(6));
                    if (r != null) bills.add(r);
                } else if (line.startsWith("@deleted,")) {
                    Expense d = Expense.fromCsv(line.substring(9));
                    if (d != null) deleted.push(d);
                } else {
                    Expense e = Expense.fromCsv(line);
                    if (e != null) list.add(e);
                }
            }
            br.close();
        } catch (Exception ex) {
            System.out.println("Could not load the file: " + ex.getMessage());
        }
        rebuild();
    }
}