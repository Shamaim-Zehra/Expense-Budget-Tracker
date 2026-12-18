package com.tracker;

import java.time.LocalDate;

// one expense: title, amount, category and date
public class Expense {
    private final String title;
    private final double amount;
    private final String category;
    private final LocalDate date;

    public Expense(String title, double amount, String category, LocalDate date) {
        this.title = title;
        this.amount = amount;
        this.category = category;
        this.date = date;
    }

    public String getTitle() { return title; }
    public double getAmount() { return amount; }
    public String getCategory() { return category; }
    public LocalDate getDate() { return date; }

    // one line of text for the save file
    public String toCsv() {
        return title.replace(",", " ") + "," + amount + "," + category + "," + date;
    }

    // builds an expense back from a line of the save file
    public static Expense fromCsv(String line) {
        try {
            String[] p = line.split(",");
            if (p.length != 4) return null;
            return new Expense(p[0], Double.parseDouble(p[1]), p[2], LocalDate.parse(p[3]));
        } catch (Exception e) {
            return null;   
        }
    }
}