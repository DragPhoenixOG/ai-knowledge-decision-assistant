package com.assistant.knowledgebase;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.apache.pdfbox.text.PDFTextStripper;
import org.springframework.stereotype.Component;

/** PDF parsing with Apache PDFBox: page counting and per-page text extraction. */
@Component
public class PdfTextExtractor {

    /**
     * Opens the PDF just far enough to count its pages.
     *
     * @throws PdfReadException if the bytes are not a readable PDF (corrupt or password-protected)
     */
    public int countPages(byte[] pdf) {
        try (PDDocument document = Loader.loadPDF(pdf)) {
            return document.getNumberOfPages();
        } catch (InvalidPasswordException e) {
            throw new PdfReadException("The PDF is password-protected. Remove the password and upload it again.", e);
        } catch (IOException | RuntimeException e) {
            throw new PdfReadException("The file could not be read as a PDF; it may be corrupt.", e);
        }
    }

    /**
     * Extracts each page's text separately so every chunk keeps an exact page number.
     * Paragraphs that PDFBox detects are separated by a blank line, which the chunker
     * uses as a preferred split point.
     */
    public List<PageText> extractPages(byte[] pdf) throws IOException {
        try (PDDocument document = Loader.loadPDF(pdf)) {
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setSortByPosition(true);
            stripper.setParagraphStart("\n");
            List<PageText> pages = new ArrayList<>(document.getNumberOfPages());
            for (int page = 1; page <= document.getNumberOfPages(); page++) {
                stripper.setStartPage(page);
                stripper.setEndPage(page);
                pages.add(new PageText(page, stripper.getText(document)));
            }
            return pages;
        }
    }

    /** The upload is not a readable PDF; the message is safe to show to the user. */
    public static class PdfReadException extends RuntimeException {
        public PdfReadException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
