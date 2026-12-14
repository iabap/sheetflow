package com.company.confirmation.excel;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class WorkbookViewTest {
    @Test void standardTemplateHasThreeAnnotatedSheetsAndMatchingSamples() throws Exception {
        byte[] template;
        try (var source = getClass().getResourceAsStream("/templates/jxls-standard.xlsx")) {
            template = source.readAllBytes();
        }
        var report = JxlsTemplate.validate(template);
        assertTrue(report.isValid(), report.errors().toString());
        assertEquals(List.of("询证函","设备报表","往来明细"), report.sheets());
        var markup = WorkbookView.create(template,true,3,true);
        var cover = markup.sheets().get(0).lines();
        assertEquals(6, cover.get(0).cells().get(0).across());
        assertEquals("${customer.name}", cover.get(2).cells().get(1).text());
        assertEquals(2, cover.get(9).cells().get(0).down());
        assertTrue(markup.sheets().get(1).lines().get(7).cells().get(0).note().contains("equipment"));
        assertTrue(markup.sheets().get(2).lines().get(7).cells().get(0).note().contains("postings"));
        assertThrows(IOException.class, () -> WorkbookView.create(template,true,4,false));

        // Offline demo consumes the same renderer, including formatted values and field coordinates.
        var fixtures = new LinkedHashMap<String,Object>();
        fixtures.put("template", template);
        fixtures.put("report", report);
        fixtures.put("markup", markup);
        for (int n : new int[]{0,1,3}) {
            var view = WorkbookView.create(template,true,n,false);
            assertEquals("2026年10月31日", view.sheets().get(0).lines().get(7).cells().get(1).text());
            var total = n == 0 ? "0.00" : n == 1 ? "80,000.50" : "143,000.50";
            assertEquals(total, view.sheets().get(0).lines().get(13).cells().get(2).text());
            for (int i : new int[]{1,2}) {
                var lines = view.sheets().get(i).lines();
                assertEquals(8+n+(i==2 ? Math.min(n,2) : 0), lines.size());
                assertEquals(total, lines.get(lines.size()-1).cells().get(4).text());
            }
            fixtures.put("view"+n, view);
            fixtures.put("output"+n, JxlsTemplate.preview(template,n));
        }
        new ObjectMapper().writeValue(Path.of("target/template-demo.json").toFile(), fixtures);
    }
}
