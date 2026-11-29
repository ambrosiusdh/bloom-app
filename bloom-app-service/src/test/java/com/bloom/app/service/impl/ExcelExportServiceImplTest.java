package com.bloom.app.service.impl;

import com.bloom.app.api.dto.response.sale.SaleResponse;
import com.bloom.app.api.dto.response.saleitem.SaleItemResponse;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;

class ExcelExportServiceImplTest {
    @Test
    void exportsNumericWholeRupiahAndKeepsFractionalQuantity() throws Exception {
        SaleResponse sale = SaleResponse.builder()
            .code("S-1")
            .subtotalAmount(new BigDecimal("5003"))
            .discountAmount(BigDecimal.ZERO)
            .totalAmount(new BigDecimal("5003"))
            .paidAmount(new BigDecimal("999999999999999"))
            .saleItems(List.of(SaleItemResponse.builder()
                .quantity(new BigDecimal("0.5000"))
                .unitPrice(new BigDecimal("10005"))
                .subtotal(new BigDecimal("5003"))
                .build()))
            .build();
        var output = new ByteArrayOutputStream();

        new ExcelExportServiceImpl().exportSaleToExcel(sale, output);

        try (var workbook = new XSSFWorkbook(new ByteArrayInputStream(output.toByteArray()))) {
            var sheet = workbook.getSheet("Kwitansi");
            var item = sheet.getRow(9);
            var paid = sheet.getRow(16).getCell(5);
            var formatter = new DataFormatter(Locale.US);
            assertThat(item.getCell(3).getStringCellValue()).isEqualTo("0.5000");
            assertThat(item.getCell(5).getCellType()).isEqualTo(CellType.NUMERIC);
            assertThat(formatter.formatCellValue(item.getCell(5))).isEqualTo("5,003");
            assertThat(paid.getCellType()).isEqualTo(CellType.NUMERIC);
            assertThat(formatter.formatCellValue(paid)).isEqualTo("999,999,999,999,999");
        }
    }
}
