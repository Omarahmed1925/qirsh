package com.qirsh.service;

import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.Charset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

import org.openpdf.text.Document;
import org.openpdf.text.Element;
import org.openpdf.text.Font;
import org.openpdf.text.FontFactory;
import org.openpdf.text.PageSize;
import org.openpdf.text.Paragraph;
import org.openpdf.text.Phrase;
import org.openpdf.text.Rectangle;
import org.openpdf.text.pdf.BaseFont;
import org.openpdf.text.pdf.ColumnText;
import org.openpdf.text.pdf.PdfPCell;
import org.openpdf.text.pdf.PdfPTable;
import org.openpdf.text.pdf.PdfReader;
import org.openpdf.text.pdf.PdfStamper;
import org.openpdf.text.pdf.PdfWriter;

import com.qirsh.dto.Statement;
import com.qirsh.dto.Statement.Line;

/** A statement to keep, print or send: the totals, then a table that continues over as many A4 pages as it needs. */
public final class StatementPdf {

    // --ink, --ink-2 and --line of the app's light theme.
    private static final Color INK = new Color(0x141a3c);
    private static final Color QUIET = new Color(0x4c5375);
    private static final Color LINE = new Color(0xd3d7e8);

    private static final Font TITLE = font(FontFactory.HELVETICA_BOLD, 20, INK);
    private static final Font TEXT = font(FontFactory.HELVETICA, 10, INK);
    private static final Font STRONG = font(FontFactory.HELVETICA_BOLD, 10, INK);
    private static final Font CELL = font(FontFactory.HELVETICA, 9, INK);
    private static final Font HEADER = font(FontFactory.HELVETICA_BOLD, 9, INK);
    private static final Font SMALL = font(FontFactory.HELVETICA, 8, QUIET);

    private static final float MARGIN = 48;
    private static final float FOOTER_HEIGHT = 24;
    /** In points, together the width between the margins. */
    private static final float[] COLUMNS = { 98, 173, 72, 72, 84 };

    /** What the standard Helvetica can print. */
    private static final Charset PRINTABLE = Charset.forName("windows-1252");

    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("MMMM uuuu", Locale.ENGLISH);
    private static final DateTimeFormatter DATE_AND_TIME = DateTimeFormatter.ofPattern("d MMM uuuu, HH:mm", Locale.ENGLISH);

    private StatementPdf() {
    }

    public static byte[] write(Statement statement) {
        try {
            return withPageNumbers(pages(statement), statement);
        } catch (IOException e) {
            throw new UncheckedIOException(e); // Nothing here leaves memory.
        }
    }

    private static byte[] pages(Statement statement) {
        var file = new ByteArrayOutputStream();
        var document = new Document(PageSize.A4, MARGIN, MARGIN, MARGIN, MARGIN + FOOTER_HEIGHT);
        PdfWriter.getInstance(document, file);
        document.addTitle("Qirsh statement, " + MONTH.format(statement.month()));
        document.open();
        document.add(new Paragraph("Qirsh statement", TITLE));
        var email = new Paragraph(14, printable(statement.email()), TEXT);
        email.setSpacingBefore(6);
        document.add(email);
        document.add(new Paragraph(16, period(statement), TEXT));
        document.add(totals(statement));
        document.add(statement.lines().isEmpty() ? noTransfers() : transfers(statement));
        document.close();
        return file.toByteArray();
    }

    /**
     * Adds the line at the bottom of each page, and at the top of all but the first whose statement it is, for when
     * printed pages get mixed up. This comes last, because only then is the number of pages known.
     */
    private static byte[] withPageNumbers(byte[] pages, Statement statement) throws IOException {
        var file = new ByteArrayOutputStream();
        try (var reader = new PdfReader(pages)) {
            var stamper = new PdfStamper(reader, file);
            int count = reader.getNumberOfPages();
            float right = PageSize.A4.getWidth() - MARGIN;
            float top = PageSize.A4.getHeight() - MARGIN + 16;
            String month = MONTH.format(statement.month());
            String email = shortened(printable(statement.email()), right - MARGIN - width(month) - 16);
            for (int page = 1; page <= count; page++) {
                var canvas = stamper.getOverContent(page);
                ColumnText.showTextAligned(canvas, Element.ALIGN_LEFT, new Phrase("Times are Cairo time", SMALL),
                        MARGIN, MARGIN, 0);
                ColumnText.showTextAligned(canvas, Element.ALIGN_RIGHT,
                        new Phrase("Page " + page + " of " + count, SMALL), right, MARGIN, 0);
                if (page > 1) {
                    ColumnText.showTextAligned(canvas, Element.ALIGN_LEFT, new Phrase(email, SMALL), MARGIN, top, 0);
                    ColumnText.showTextAligned(canvas, Element.ALIGN_RIGHT, new Phrase(month, SMALL), right, top, 0);
                }
            }
            stamper.close();
        }
        return file.toByteArray();
    }

    /** Page 1 has the whole address. This one line must not run into the month beside it. */
    private static String shortened(String text, float space) {
        if (width(text) <= space) {
            return text;
        }
        int length = text.length();
        while (width(text.substring(0, length) + "...") > space) {
            length--;
        }
        return text.substring(0, length) + "...";
    }

    private static float width(String text) {
        return SMALL.getBaseFont().getWidthPoint(text, SMALL.getSize());
    }

    /** "1 to 31 December 2026", or "1 to 25 December 2026 so far". */
    private static String period(Statement statement) {
        int lastDay = statement.lastDay().getDayOfMonth();
        return (lastDay == 1 ? "1 " : "1 to " + lastDay + " ") + MONTH.format(statement.month())
                + (statement.soFar() ? " so far" : "");
    }

    private static PdfPTable totals(Statement statement) {
        var table = new PdfPTable(new float[] { 110, 130 });
        table.setTotalWidth(240);
        table.setLockedWidth(true);
        table.setHorizontalAlignment(Element.ALIGN_LEFT);
        table.setSpacingBefore(20);
        table.setSpacingAfter(20);
        total(table, "Opening balance", statement.opening(), TEXT);
        total(table, "Money in", statement.in(), TEXT);
        total(table, "Money out", statement.out(), TEXT);
        total(table, "Closing balance", statement.closing(), STRONG);
        return table;
    }

    private static void total(PdfPTable table, String name, long amount, Font font) {
        row(table, cell(name, font, Element.ALIGN_LEFT), cell(amount(amount) + " EGP", font, Element.ALIGN_RIGHT));
    }

    /** A table too. A paragraph would come before the totals when the text is copied or read aloud. */
    private static PdfPTable noTransfers() {
        var table = new PdfPTable(1);
        table.setWidthPercentage(100);
        var cell = cell("No transfers this month.", TEXT, Element.ALIGN_LEFT);
        cell.setBorder(Rectangle.NO_BORDER);
        row(table, cell);
        return table;
    }

    private static PdfPTable transfers(Statement statement) {
        var table = new PdfPTable(COLUMNS);
        table.setWidthPercentage(100);
        table.setHeaderRows(1);
        row(table, header("Date and time", Element.ALIGN_LEFT), header("Description", Element.ALIGN_LEFT),
                header("In (EGP)", Element.ALIGN_RIGHT), header("Out (EGP)", Element.ALIGN_RIGHT),
                header("Balance (EGP)", Element.ALIGN_RIGHT));
        for (Line line : statement.lines()) {
            row(table, cell(DATE_AND_TIME.format(line.time()), CELL, Element.ALIGN_LEFT),
                    cell(line.description(), CELL, Element.ALIGN_LEFT),
                    cell(line.in() == 0 ? "" : amount(line.in()), CELL, Element.ALIGN_RIGHT),
                    cell(line.out() == 0 ? "" : amount(line.out()), CELL, Element.ALIGN_RIGHT),
                    cell(amount(line.balance()), CELL, Element.ALIGN_RIGHT));
        }
        return table;
    }

    /** The first and last cell line up with the margins. */
    private static void row(PdfPTable table, PdfPCell... cells) {
        cells[0].setPaddingLeft(0);
        cells[cells.length - 1].setPaddingRight(0);
        for (PdfPCell cell : cells) {
            table.addCell(cell);
        }
    }

    private static PdfPCell header(String text, int alignment) {
        var cell = cell(text, HEADER, alignment);
        cell.setBorderColor(INK);
        return cell;
    }

    private static PdfPCell cell(String text, Font font, int alignment) {
        var cell = new PdfPCell(new Phrase(printable(text), font));
        cell.setHorizontalAlignment(alignment);
        cell.setBorder(Rectangle.BOTTOM);
        cell.setBorderColor(LINE);
        cell.setPadding(4);
        cell.setLeading(0, 1.25f);
        return cell;
    }

    private static Font font(String name, float size, Color color) {
        return FontFactory.getFont(name, BaseFont.WINANSI, BaseFont.NOT_EMBEDDED, size, Font.NORMAL, color);
    }

    /** Anything the font doesn't have becomes a question mark, so it is seen to be missing and never stops the file. */
    private static String printable(String text) {
        return new String(text.getBytes(PRINTABLE), PRINTABLE);
    }

    /** 125075 → "1,250.75" */
    private static String amount(long piasters) {
        return (piasters < 0 ? "-" : "")
                + String.format(Locale.ROOT, "%,d.%02d", Math.abs(piasters / 100), Math.abs(piasters % 100));
    }
}
