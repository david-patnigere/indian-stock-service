package com.valuation.indian_stock_service.service;

import com.microsoft.playwright.*;
import com.valuation.indian_stock_service.controller.CompanyController;
import com.valuation.indian_stock_service.model.JobStatusResponse;
import org.springframework.stereotype.Service;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

@Service
public class CompanyAnnualReportFinderService {

  private final DataService  dataService;
  private final CompanyService companyService;

  private final Map<String, JobStatusResponse> jobTracker = new ConcurrentHashMap<>();

  private static final Logger LOG = Logger.getLogger(CompanyController.class.getName());

  public CompanyAnnualReportFinderService(DataService dataService, CompanyService companyService) {
    this.dataService = dataService;
    this.companyService = companyService;
  }

  public JobStatusResponse initialDataFetch(String companyName) {
    if (this.companyService.isCompanyDataComplete(companyName)) {
      // immediately return if data already present
      return new JobStatusResponse(null, "COMPLETED", "Data already present", null);
    }
    return null;
  }

  public void downloadAnnualReport(String companyName) {
    downloadAnnualReportStatus(companyName);
  }

  public JobStatusResponse downloadAnnualReportStatus(String companyName) {
    Set<String> failureReasons = new LinkedHashSet<>();
    Set<String> availableYears = new HashSet<>();
    int downloadedReports = 0;

    try (Playwright playwright = Playwright.create()) {
      Browser browser = playwright.chromium().launch(new BrowserType.LaunchOptions().setHeadless(false));
      BrowserContext context = browser.newContext();
      Page page = context.newPage();

      String url = "https://www.nseindia.com/companies-listing/corporate-filings-annual-reports";
      page.navigate(url);
      page.waitForSelector("#ARCompanyInput");

      page.locator("#ARCompanyInput").fill(companyName);
      page.locator("#annualReportFilter_equities").click();
      page.waitForSelector("#CFannualreportEquityTable");
      page.waitForSelector("#CFannualreportEquityTable > tbody > tr");

      Locator rows = page.locator("#CFannualreportEquityTable > tbody > tr");
      int rowCount = rows.count();
      Set<String> processedYears = new HashSet<>();

      for (int i = 0; i < rowCount && downloadedReports < 5; i++) {
        try {
          Locator currentRow = rows.nth(i);
          String toYear = currentRow.locator("td").nth(2).textContent().trim();
          if (toYear.isEmpty()) {
            continue;
          }

          if (!processedYears.add(toYear)) {
            continue;
          }
          availableYears.add(toYear);

          Locator downloadLink = currentRow.locator("td").nth(3).locator("a").first();
          String fileUrl = (String) downloadLink.evaluate("node => node.href");

          if (fileUrl == null || fileUrl.isEmpty()) {
            String reason = "No download link was available for report year " + toYear;
            failureReasons.add(reason);
            LOG.warning(reason);
            continue;
          }

          APIResponse apiResponse = page.request().get(fileUrl);
          if (!apiResponse.ok()) {
            String reason = "The NSE download failed for report year " + toYear
              + " with HTTP status " + apiResponse.status();
            failureReasons.add(reason);
            LOG.warning(reason);
            continue;
          }

          byte[] fileBytes = apiResponse.body();
          String contentType = apiResponse.headers().get("content-type");
          String normalizedContentType = contentType == null
            ? ""
            : contentType.toLowerCase().split(";")[0].trim();
          byte[] pdfBytes;

          if ("application/zip".equals(normalizedContentType)) {
            try {
              pdfBytes = extractDataFromZip(fileBytes);
            } catch (IOException e) {
              String reason = "The ZIP archive for report year " + toYear
                + " could not be read: " + e.getMessage();
              failureReasons.add(reason);
              LOG.warning(reason);
              continue;
            }
          } else if ("application/pdf".equals(normalizedContentType)) {
            pdfBytes = fileBytes;
          } else {
            String reason = "The report for year " + toYear
              + " had an unsupported content type: " + (contentType == null ? "missing" : contentType);
            failureReasons.add(reason);
            LOG.warning(reason);
            continue;
          }

          if (pdfBytes.length == 0) {
            String reason = "The downloaded report for year " + toYear + " was empty";
            failureReasons.add(reason);
            LOG.warning(reason);
            continue;
          }

          Path outputPath = Paths.get("src/main/resources/reports/"
            + companyName + "_Annual_Report_" + toYear + ".pdf");
          Files.createDirectories(outputPath.getParent());
          try (InputStream is = new ByteArrayInputStream(pdfBytes)) {
            Files.copy(is, outputPath, StandardCopyOption.REPLACE_EXISTING);
            downloadedReports++;
            LOG.info("Saved annual report for " + companyName + " for year " + toYear);
          } catch (IOException e) {
            String reason = "The report for year " + toYear + " could not be saved: " + e.getMessage();
            failureReasons.add(reason);
            LOG.warning(reason);
          }
        } catch (RuntimeException e) {
          String reason = "A report row could not be processed: " + e.getMessage();
          failureReasons.add(reason);
          LOG.warning(reason);
        }
      }

      browser.close();
    } catch (Exception e) {
      String reason = "The NSE annual-report service could not be accessed: " + e.getMessage();
      failureReasons.add(reason);
      LOG.severe(reason);
    }

    return buildAnnualReportStatus(companyName, downloadedReports, availableYears, failureReasons);
  }

  private JobStatusResponse buildAnnualReportStatus(
    String companyName,
    int downloadedReports,
    Set<String> availableYears,
    Set<String> failureReasons
  ) {
    Map<String, Object> details = new HashMap<>();
    details.put("downloadedReports", downloadedReports);
    details.put("requiredReports", 5);
    details.put("availableEntries", availableYears.size());
    details.put("dcfCalculationAllowed", downloadedReports == 5);

    if (downloadedReports == 5) {
      return new JobStatusResponse(
        null,
        "COMPLETED",
        "5 annual reports were obtained for " + companyName + ".",
        details
      );
    }

    if (availableYears.size() < 5) {
      failureReasons.add("The NSE website returned only " + availableYears.size()
        + " distinct annual-report entries for " + companyName + "; fewer than the required 5.");
    } else if (downloadedReports < 5) {
      failureReasons.add(downloadedReports
        + " reports could be downloaded from 5 or more available NSE entries.");
    }

    String reasons = failureReasons.isEmpty()
      ? "The required reports were not available."
      : String.join("; ", failureReasons);

    details.put("reason", reasons);

    String message = "Only " + downloadedReports
      + " of 5 reports were obtained. Reason: " + reasons
      + " DCF Calculation cannot be done.";

    return new JobStatusResponse(null, "INCOMPLETE", message, details);
  }

  // method to extract data from zip files
  private byte[] extractDataFromZip(byte[] zipFileBytes) throws IOException {
    try (ByteArrayInputStream bais = new ByteArrayInputStream(zipFileBytes)) {
      ZipInputStream zis = new ZipInputStream(bais);

      ZipEntry zEntry;
      while ((zEntry = zis.getNextEntry()) != null) {
        // check if the current file in the zip is a pdf
        if (!zEntry.isDirectory() && zEntry.getName().toLowerCase().endsWith(".pdf")) {
          ByteArrayOutputStream baos = new ByteArrayOutputStream();
          byte[] data = new byte[8192];
          int bytesRead;

          // read the pdf bytes into our baos buffer
          while ((bytesRead = zis.read(data, 0, data.length)) != -1) {
            baos.write(data, 0, bytesRead);
          }
          zis.closeEntry();
          return baos.toByteArray(); // return the raw pdf bytes
        }
      }
      zis.closeEntry();
    }
    throw new IOException("No PDF file found in the provided ZIP archive.");
  }
}
