package com.togg.companion.core;

import org.junit.Test;

import static org.junit.Assert.*;

public class CostOverviewRecordTest {
    @Test public void parsesFullCostOverviewPayload() throws Exception {
        String json = "{"
                + "\"currentOdometerKm\":6977,"
                + "\"odometerSource\":\"live_cloud\","
                + "\"settings\":{\"homeChargingEnabled\":false,\"homeTariffTryPerKwh\":2.59,"
                + "\"homeAcLossPct\":10,\"fallbackTryPerKwh\":9.5,\"includeGiftCards\":true,\"includeIdleFees\":true},"
                + "\"lifetime\":{\"invoiceCount\":43,\"giftCardCount\":1,\"totalKwh\":1993.26,\"totalTry\":19308.38,"
                + "\"totalTryExclIdle\":19128.38,\"idleFeesTry\":180,\"blendedTryPerKwh\":9.6,\"avgKwhPer100Km\":28.57,\"costPerKmTry\":2.77},"
                + "\"period\":{\"days\":30,\"distanceKm\":1200,\"consumedKwh\":240,\"estimatedCostTry\":2304,"
                + "\"estimatedCostPerKmTry\":1.92,\"invoicedTry\":3500,\"invoicedKwh\":380,\"invoiceCount\":9,\"effectiveTryPerKwh\":9.6},"
                + "\"daily\":[{\"date\":\"2026-12-28\",\"distanceKm\":50,\"consumedKwh\":10,\"kwhSource\":\"trips\","
                + "\"estimatedCostTry\":96,\"estimatedCostPerKmTry\":1.92,\"invoicedTry\":0,\"invoicedKwh\":0,\"invoiceCount\":0}],"
                + "\"providers\":[{\"provider\":\"Trugo\",\"count\":5,\"totalKwh\":200,\"totalTry\":2400,\"avgTryPerKwh\":12.0}],"
                + "\"invoices\":[{\"id\":\"inv_1\",\"invoiceNo\":\"TAA1\",\"chargedDate\":\"2026-12-25\",\"provider\":\"Trugo\","
                + "\"entryType\":\"sarj\",\"kwh\":32.29,\"totalTry\":386.9,\"unitPriceTry\":11.98,\"sourceNote\":\"Gmail PDF\"}],"
                + "\"chargingSessions\":[{\"id\":\"chg_1\",\"chargedDate\":\"2026-12-25\",\"socStart\":30,\"socEnd\":70,"
                + "\"estimatedKwh\":35.4,\"maxPowerKw\":150,\"isHome\":false,\"matchedInvoiceId\":\"inv_1\",\"estimatedCostTry\":null}]"
                + "}";

        CostOverviewRecord record = CostOverviewRecord.parseOverview(json);
        assertEquals(6977.0, record.currentOdometerKm, 0.01);
        assertEquals("live_cloud", record.odometerSource);
        assertFalse(record.settings.homeChargingEnabled);
        assertEquals(43, record.lifetime.invoiceCount);
        assertEquals(2.77, record.lifetime.costPerKmTry, 0.001);
        assertEquals(30, record.period.days);
        assertEquals(1, record.daily.size());
        assertEquals("2026-12-28", record.daily.get(0).date);
        assertEquals(1, record.providers.size());
        assertEquals("Trugo", record.providers.get(0).provider);
        assertEquals(1, record.invoices.size());
        assertEquals("Şarj", record.invoices.get(0).typeLabelTr());
        assertEquals(1, record.chargingSessions.size());
        assertEquals("inv_1", record.chargingSessions.get(0).matchedInvoiceId);
    }

    @Test public void parsesInvoiceImportResult() throws Exception {
        String json = "{\"ok\":true,\"result\":{\"inserted\":4,\"updated\":40,\"skipped\":0,\"totalProcessed\":44,\"anchorsUpserted\":7,\"matchedSessions\":2}}";
        CostOverviewRecord.InvoiceImportResult res = CostOverviewRecord.parseImportResult(json);
        assertEquals(4, res.inserted);
        assertEquals(40, res.updated);
        assertEquals(44, res.totalProcessed);
        assertEquals(7, res.anchorsUpserted);
        assertEquals(2, res.matchedSessions);
    }

    @Test public void parsesPeriodScopedKpisAndProviders() throws Exception {
        String json = "{"
                + "\"currentOdometerKm\":7155,"
                + "\"odometerSource\":\"live_cloud\","
                + "\"period\":{\"days\":7,\"distanceKm\":480,\"consumedKwh\":110,\"estimatedCostTry\":990,"
                + "\"estimatedCostPerKmTry\":2.06,\"invoicedTry\":1071.5,\"invoicedKwh\":124.78,\"invoiceCount\":3,"
                + "\"effectiveTryPerKwh\":8.59,\"totalTry\":1071.5,\"idleFeesTry\":0,\"energyInvoiceCount\":3,"
                + "\"blendedTryPerKwh\":8.59,\"costPerKmTry\":2.23,\"avgKwhPer100Km\":25.99,"
                + "\"untrackedDistanceKm\":95.4,\"unmatchedChargingKwh\":18.4,"
                + "\"providers\":[{\"provider\":\"B-Force\",\"count\":1,\"totalKwh\":59.49,\"totalTry\":522.94,\"avgTryPerKwh\":8.79}]}"
                + "}";
        CostOverviewRecord record = CostOverviewRecord.parseOverview(json);
        assertEquals(7, record.period.days);
        assertEquals(1071.5, record.period.totalTry, 0.01);
        assertEquals(3, record.period.energyInvoiceCount);
        assertEquals(8.59, record.period.blendedTryPerKwh, 0.01);
        assertEquals(2.23, record.period.costPerKmTry, 0.01);
        assertEquals(25.99, record.period.avgKwhPer100Km, 0.01);
        assertEquals(95.4, record.period.untrackedDistanceKm, 0.01);
        assertEquals(18.4, record.period.unmatchedChargingKwh, 0.01);
        assertEquals(1, record.period.providers.size());
        assertEquals("B-Force", record.period.providers.get(0).provider);
    }
}
