package com.valuation.indian_stock_service.controller;

import com.valuation.indian_stock_service.model.JobStatusResponse;
import com.valuation.indian_stock_service.service.CompanyAnnualReportFinderService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.util.logging.Logger;

@RestController
@CrossOrigin
public class ReportsController {

  private static final Logger LOG = Logger.getLogger(FinancialDataController.class.getName());
  CompanyAnnualReportFinderService carfs;

  @Autowired
  public ReportsController(CompanyAnnualReportFinderService carfs) { this.carfs = carfs; }

  @GetMapping("/in/reports/{companyName}")
  public ResponseEntity<JobStatusResponse> fetchReports(@PathVariable String companyName) {
    LOG.info("Fetching Annual Reports for Company: " + companyName);
    JobStatusResponse status = carfs.downloadAnnualReportStatus(companyName);

    if ("INCOMPLETE".equals(status.getStatus())) {
      LOG.warning(status.getMessage());
    } else {
      LOG.info(status.getMessage());
    }

    return new ResponseEntity<>(status, HttpStatus.OK);
  }
}
