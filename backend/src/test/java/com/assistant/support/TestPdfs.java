package com.assistant.support;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;

/** TEST ONLY. Builds real PDFs with PDFBox: one string per page, paragraphs split by blank lines. */
public final class TestPdfs {

    private static final int WRAP_CHARS = 95;
    private static final int MAX_LINES_PER_PAGE = 50;

    private TestPdfs() {
    }

    public static byte[] pdf(List<String> pages) {
        PDType1Font font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
        try (PDDocument document = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            for (String pageText : pages) {
                PDPage page = new PDPage(PDRectangle.LETTER);
                document.addPage(page);
                List<String> lines = layout(pageText);
                if (lines.isEmpty()) {
                    continue; // blank page: no text at all
                }
                try (PDPageContentStream content = new PDPageContentStream(document, page)) {
                    content.beginText();
                    content.setFont(font, 11);
                    content.setLeading(14);
                    content.newLineAtOffset(50, 740);
                    for (String line : lines) {
                        if (!line.isEmpty()) {
                            content.showText(line);
                        }
                        content.newLine();
                    }
                    content.endText();
                }
            }
            document.save(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** A PDF whose every page has a couple of paragraphs of distinct text. */
    public static byte[] pdfWithPages(int pageCount) {
        return pdf(IntStream.rangeClosed(1, pageCount)
            .mapToObj(p -> "Section " + p + " of the sample handbook describes topic number " + p + ". "
                + "Members should read this section carefully before applying.\n\n"
                + "Questions about section " + p + " go to the administration office.")
            .toList());
    }

    private static List<String> layout(String pageText) {
        List<String> lines = new ArrayList<>();
        String[] paragraphs = pageText.strip().split("\\n\\s*\\n");
        for (int p = 0; p < paragraphs.length; p++) {
            if (paragraphs[p].isBlank()) {
                continue;
            }
            if (p > 0) {
                lines.add("");
            }
            StringBuilder line = new StringBuilder();
            for (String word : paragraphs[p].strip().split("\\s+")) {
                if (line.length() + word.length() + 1 > WRAP_CHARS) {
                    lines.add(line.toString());
                    line.setLength(0);
                }
                if (line.length() > 0) {
                    line.append(' ');
                }
                line.append(word);
            }
            lines.add(line.toString());
        }
        if (lines.size() > MAX_LINES_PER_PAGE) {
            throw new IllegalArgumentException("Page text too long for one page: " + lines.size() + " lines");
        }
        return lines;
    }
}
