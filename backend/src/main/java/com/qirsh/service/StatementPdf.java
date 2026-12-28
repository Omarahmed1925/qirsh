package com.qirsh.service;

import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.Charset;
import java.util.List;
import java.util.stream.Collectors;

import org.openpdf.text.Document;
import org.openpdf.text.Element;
import org.openpdf.text.Font;
import org.openpdf.text.FontFactory;
import org.openpdf.text.PageSize;
import org.openpdf.text.Phrase;
import org.openpdf.text.Rectangle;
import org.openpdf.text.pdf.BaseFont;
import org.openpdf.text.pdf.ColumnText;
import org.openpdf.text.pdf.FontSelector;
import org.openpdf.text.pdf.PdfContentByte;
import org.openpdf.text.pdf.PdfPCell;
import org.openpdf.text.pdf.PdfPTable;
import org.openpdf.text.pdf.PdfReader;
import org.openpdf.text.pdf.PdfStamper;
import org.openpdf.text.pdf.PdfWriter;

import com.qirsh.dto.Statement;
import com.qirsh.dto.Statement.Line;
import com.qirsh.model.Language;
import com.qirsh.util.Money;
import com.qirsh.util.Words;

/** A statement to keep, print or send: the totals, then a table that continues over as many A4 pages as it needs. */
public final class StatementPdf {

    // --ink, --ink-2 and --line of the app's light theme.
    private static final Color INK = new Color(0x141a3c);
    private static final Color QUIET = new Color(0x4c5375);
    private static final Color LINE = new Color(0xd3d7e8);

    private static final Style TITLE = new Style(true, 20, INK);
    private static final Style TEXT = new Style(false, 10, INK);
    private static final Style STRONG = new Style(true, 10, INK);
    private static final Style CELL = new Style(false, 9, INK);
    private static final Style HEADER = new Style(true, 9, INK);
    private static final Style SMALL = new Style(false, 8, QUIET);

    private static final float MARGIN = 48;
    private static final float FOOTER_HEIGHT = 24;
    /** In points, together the width between the margins. */
    private static final float[] COLUMNS = { 98, 173, 72, 72, 84 };

    /** What the standard Helvetica can print. */
    private static final Charset PRINTABLE = Charset.forName("windows-1252");

    private final Statement statement;
    private final Language language;
    private final boolean arabic;

    private StatementPdf(Statement statement) {
        this.statement = statement;
        this.language = statement.language();
        this.arabic = language == Language.AR;
    }

    public static byte[] write(Statement statement) {
        try {
            var pdf = new StatementPdf(statement);
            return pdf.withPageNumbers(pdf.pages());
        } catch (IOException e) {
            throw new UncheckedIOException(e); // Nothing here leaves memory.
        }
    }

    private byte[] pages() {
        var file = new ByteArrayOutputStream();
        var document = new Document(PageSize.A4, MARGIN, MARGIN, MARGIN, MARGIN + FOOTER_HEIGHT);
        PdfWriter.getInstance(document, file);
        document.addTitle(say("Qirsh statement, %s", "كشف حساب قرش، %s", month()));
        document.open();
        document.add(heading());
        document.add(totals());
        document.add(statement.lines().isEmpty() ? noTransfers() : transfers());
        document.close();
        return file.toByteArray();
    }

    /**
     * Adds the line at the bottom of each page, and at the top of all but the first whose statement it is, for when
     * printed pages get mixed up. This comes last, because only then is the number of pages known.
     */
    private byte[] withPageNumbers(byte[] pages) throws IOException {
        var file = new ByteArrayOutputStream();
        try (var reader = new PdfReader(pages)) {
            var stamper = new PdfStamper(reader, file);
            int count = reader.getNumberOfPages();
            float right = PageSize.A4.getWidth() - MARGIN;
            float top = PageSize.A4.getHeight() - MARGIN + 16;
            String email = shortened(printable(statement.email()), right - MARGIN - width(month()) - 16);
            for (int page = 1; page <= count; page++) {
                var canvas = stamper.getOverContent(page);
                atStart(canvas, say("Times are Cairo time", "الأوقات بتوقيت القاهرة"), MARGIN);
                atEnd(canvas, say("Page %s of %s", "صفحة %s من %s", page, count), MARGIN);
                if (page > 1) {
                    atStart(canvas, email, top);
                    atEnd(canvas, month(), top);
                }
            }
            stamper.close();
        }
        return file.toByteArray();
    }

    /** On the side where reading starts. */
    private void atStart(PdfContentByte canvas, String text, float y) {
        line(canvas, text, arabic, y);
    }

    private void atEnd(PdfContentByte canvas, String text, float y) {
        line(canvas, text, !arabic, y);
    }

    private void line(PdfContentByte canvas, String text, boolean right, float y) {
        ColumnText.showTextAligned(canvas, right ? Element.ALIGN_RIGHT : Element.ALIGN_LEFT, phrase(text, SMALL),
                right ? PageSize.A4.getWidth() - MARGIN : MARGIN, y, 0, direction(), 0);
    }

    /** Page 1 has the whole address. This one line must not run into the month beside it. */
    private String shortened(String text, float space) {
        if (width(text) <= space) {
            return text;
        }
        int length = text.length();
        while (width(text.substring(0, length) + "...") > space) {
            length--;
        }
        return text.substring(0, length) + "...";
    }

    private float width(String text) {
        return ColumnText.getWidth(phrase(text, SMALL), direction(), 0);
    }

    /** The title, whose it is and the period. A table, because only cells can be read from the right. */
    private PdfPTable heading() {
        var table = new PdfPTable(1);
        table.setWidthPercentage(100);
        for (PdfPCell cell : List.of(cell(say("Qirsh statement", "كشف حساب قرش"), TITLE, Element.ALIGN_LEFT),
                cell(statement.email(), TEXT, Element.ALIGN_LEFT), cell(period(), TEXT, Element.ALIGN_LEFT))) {
            cell.setBorder(Rectangle.NO_BORDER);
            cell.setPaddingTop(0);
            row(table, cell);
        }
        return table;
    }

    private String month() {
        return Words.date("MMMM uuuu", language).format(statement.month());
    }

    /** "1 to 31 December 2026", or "1 to 25 December 2026 so far". */
    private String period() {
        int lastDay = statement.lastDay().getDayOfMonth();
        String days = lastDay == 1 ? say("1 %s", "1 %s", month()) : say("1 to %s %s", "من 1 إلى %s %s", lastDay, month());
        return statement.soFar() ? say("%s so far", "%s حتى الآن", days) : days;
    }

    private PdfPTable totals() {
        var table = new PdfPTable(arabic ? new float[] { 130, 130 } : new float[] { 110, 130 });
        table.setTotalWidth(arabic ? 260 : 240);
        table.setLockedWidth(true);
        table.setHorizontalAlignment(arabic ? Element.ALIGN_RIGHT : Element.ALIGN_LEFT);
        table.setSpacingBefore(20);
        table.setSpacingAfter(20);
        total(table, say("Opening balance", "الرصيد الافتتاحي (ج.م)"), statement.opening(), TEXT);
        total(table, say("Money in", "المبلغ الداخل (ج.م)"), statement.in(), TEXT);
        total(table, say("Money out", "المبلغ الخارج (ج.م)"), statement.out(), TEXT);
        total(table, say("Closing balance", "الرصيد الختامي (ج.م)"), statement.closing(), STRONG);
        return table;
    }

    private void total(PdfPTable table, String name, long amount, Style style) {
        row(table, cell(name, style, Element.ALIGN_LEFT), number(Money.format(amount) + (arabic ? "" : " EGP"), style));
    }

    /** A table too. A paragraph would come before the totals when the text is copied or read aloud. */
    private PdfPTable noTransfers() {
        var table = new PdfPTable(1);
        table.setWidthPercentage(100);
        var cell = cell(say("No transfers this month.", "لا توجد حركات هذا الشهر."), TEXT, Element.ALIGN_LEFT);
        cell.setBorder(Rectangle.NO_BORDER);
        row(table, cell);
        return table;
    }

    private PdfPTable transfers() {
        // The widths count from the left, and the first column is at the right in Arabic.
        var table = new PdfPTable(arabic ? new float[] { 84, 72, 72, 173, 98 } : COLUMNS);
        table.setWidthPercentage(100);
        table.setHeaderRows(1);
        row(table, header(say("Date and time", "التاريخ والوقت"), Element.ALIGN_LEFT),
                header(say("Description", "الوصف"), Element.ALIGN_LEFT),
                header(say("In (EGP)", "داخل (ج.م)"), Element.ALIGN_RIGHT),
                header(say("Out (EGP)", "خارج (ج.م)"), Element.ALIGN_RIGHT),
                header(say("Balance (EGP)", "الرصيد (ج.م)"), Element.ALIGN_RIGHT));
        var dateAndTime = Words.date(arabic ? "d MMM uuuu، HH:mm" : "d MMM uuuu, HH:mm", language);
        for (Line line : statement.lines()) {
            row(table, cell(dateAndTime.format(line.time()), CELL, Element.ALIGN_LEFT),
                    cell(line.description(), CELL, Element.ALIGN_LEFT),
                    number(line.in() == 0 ? "" : Money.format(line.in()), CELL),
                    number(line.out() == 0 ? "" : Money.format(line.out()), CELL),
                    number(Money.format(line.balance()), CELL));
        }
        return table;
    }

    /** The first and last cell line up with the margins. */
    private void row(PdfPTable table, PdfPCell... cells) {
        table.setRunDirection(direction());
        PdfPCell first = cells[0], last = cells[cells.length - 1];
        (arabic ? last : first).setPaddingLeft(0);
        (arabic ? first : last).setPaddingRight(0);
        for (PdfPCell cell : cells) {
            table.addCell(cell);
        }
    }

    private PdfPCell header(String text, int alignment) {
        var cell = cell(text, HEADER, alignment);
        cell.setBorderColor(INK);
        return cell;
    }

    /** An amount is read from the left in both languages, so its sign stays in front. It lies at the end of its cell. */
    private PdfPCell number(String text, Style style) {
        var cell = cell(text, style, arabic ? Element.ALIGN_LEFT : Element.ALIGN_RIGHT);
        cell.setRunDirection(PdfWriter.RUN_DIRECTION_LTR);
        return cell;
    }

    /** In Arabic, "left" is where reading starts: the right side. */
    private PdfPCell cell(String text, Style style, int alignment) {
        var cell = new PdfPCell(phrase(text, style));
        cell.setRunDirection(direction());
        cell.setHorizontalAlignment(alignment);
        cell.setBorder(Rectangle.BOTTOM);
        cell.setBorderColor(LINE);
        cell.setPadding(4);
        cell.setLeading(0, arabic ? 1.5f : 1.25f);
        return cell;
    }

    private int direction() {
        return arabic ? PdfWriter.RUN_DIRECTION_RTL : PdfWriter.RUN_DIRECTION_LTR;
    }

    private String say(String english, String inArabic, Object... values) {
        return Words.of(english, inArabic).with(values).in(language);
    }

    /** Each letter gets the font that has it. */
    private Phrase phrase(String text, Style style) {
        return arabic ? style.both().process(printable(text)) : new Phrase(printable(text), style.latin());
    }

    /** Anything the fonts don't have becomes a question mark, so it is seen to be missing and never stops the file. */
    private String printable(String text) {
        return text.codePoints().mapToObj(c -> isLatin(c) || arabic && Style.ARABIC.charExists(c) ? Character.toString(c) : "?")
                .collect(Collectors.joining());
    }

    private static boolean isLatin(int character) {
        String text = Character.toString(character);
        return new String(text.getBytes(PRINTABLE), PRINTABLE).equals(text);
    }

    private record Style(boolean bold, float size, Color color) {

        static final BaseFont ARABIC = embedded("NotoNaskhArabic-Regular.ttf");
        private static final BaseFont ARABIC_BOLD = embedded("NotoNaskhArabic-Bold.ttf");

        Font latin() {
            return FontFactory.getFont(bold ? FontFactory.HELVETICA_BOLD : FontFactory.HELVETICA, BaseFont.WINANSI,
                    BaseFont.NOT_EMBEDDED, size, Font.NORMAL, color);
        }

        FontSelector both() {
            var fonts = new FontSelector();
            fonts.addFont(latin());
            fonts.addFont(new Font(bold ? ARABIC_BOLD : ARABIC, size, Font.NORMAL, color));
            return fonts;
        }

        private static BaseFont embedded(String file) {
            try (var font = StatementPdf.class.getResourceAsStream("/fonts/" + file)) {
                return BaseFont.createFont(file, BaseFont.IDENTITY_H, BaseFont.EMBEDDED, true, font.readAllBytes(), null);
            } catch (IOException e) {
                throw new UncheckedIOException(e); // It is part of the program.
            }
        }
    }
}
