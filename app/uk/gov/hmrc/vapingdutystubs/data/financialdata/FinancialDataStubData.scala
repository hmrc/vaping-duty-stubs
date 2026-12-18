/*
 * Copyright 2026 HM Revenue & Customs
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package uk.gov.hmrc.vapingdutystubs.data.financialdata

import uk.gov.hmrc.vapingdutystubs.models.ReturnPeriod
import uk.gov.hmrc.vapingdutystubs.models.financialdata.*
import uk.gov.hmrc.vapingdutystubs.models.obligations.{ObligationDetails, ObligationState, ObligationStatus}
import uk.gov.hmrc.vapingdutystubs.models.returns.ReturnSubmission

import java.time.{Instant, LocalDate}

object FinancialDataStubData {


  private val unallocatedMainTransaction = "0060"
  private val returnMainTransaction = "4060"
  private val interestMainTransaction = "4061"
  private val centralAssessmentMainTransaction = "4062"

  private val newChargeDocumentType = "TRM New Charge"
  private val interestDocumentType = "Interest Document"
  private val dutySubTransaction = "3392"
  private val interestSubTransaction = "3393"

  // Outstanding charge document values - a return charge (4060) and a central assessment (4062)
  // share the same document shape and differ only by these
  private val returnDocumentNumberPrefix = "1"
  private val centralAssessmentDocumentNumberPrefix = "5"
  private val clearedReturnDocumentNumberPrefix = "2"
  private val clearedCentralAssessmentDocumentNumberPrefix = "7"
  private val returnChargeDescription = "VPD Return"
  private val centralAssessmentChargeDescription = "VPD Central Assessment"

  // Interest document values - late payment interest (4061) and central assessment interest (4063)
  // share the same document shape and differ only by these
  private val centralAssessmentInterestMainTransaction = "4063"
  private val interestDocumentNumberPrefix = "4"
  private val centralAssessmentInterestDocumentNumberPrefix = "6"
  private val interestChargeDescription = "Vaping Duty Return Interest"
  private val centralAssessmentInterestChargeDescription = "Vaping Duty Central Assessment Interest"
  
  // Clearing reason codes
  private val clearingReasonIncomingPayment = "01"

  // A payment on account (0060) on another regime's contract object - vaping-duty-finance drops it,
  // so it must not appear on view payments
  private val nonVpdContractObjectType = "ZAPD"
  private val nonVpdPaymentChargeDescription = "Payment on Account"
  private val nonVpdPaymentSubTransaction = "0000"
  private val allTransactionTypesDocumentNumberPrefix = "8"

  def calculateTotalisation(documentDetails: Seq[DocumentDetails]): Option[Totalisation] = {
    if (documentDetails.isEmpty) {
      None
    } else {
      val today = LocalDate.now()
      
      val (overdue, notYetDue, credit) = documentDetails.foldLeft((BigDecimal(0), BigDecimal(0), BigDecimal(0))) {
        case ((overdueAcc, notYetDueAcc, creditAcc), doc) =>
          val outstanding = doc.documentOutstandingAmount
          
          // Credit amounts are negative outstanding amounts or unallocated payments
          if (outstanding < 0 || doc.documentType == "Payment on Account") {
            (overdueAcc, notYetDueAcc, creditAcc + outstanding.abs)
          } else if (outstanding > 0) {
            // Check if overdue based on line item net due dates
            val isOverdue = doc.lineItemDetails.exists { lineItem =>
              lineItem.netDueDate.isBefore(today)
            }
            
            if (isOverdue) {
              (overdueAcc + outstanding, notYetDueAcc, creditAcc)
            } else {
              (overdueAcc, notYetDueAcc + outstanding, creditAcc)
            }
          } else {
            (overdueAcc, notYetDueAcc, creditAcc)
          }
      }
      
      val balance = overdue + notYetDue - credit
      
      Some(Totalisation(
        regimeTotalisation = Some(RegimeTotalisation(
          totalAccountOverdue = if (overdue > 0) Some(overdue) else None,
          totalAccountNotYetDue = if (notYetDue > 0) Some(notYetDue) else None,
          totalAccountCredit = if (credit > 0) Some(credit) else None,
          totalAccountBalance = Some(balance)
        ))
      ))
    }
  }

  private val dateTypeBilling = "BILLING"

  // Mirrors ETMP's selectionCriteria.dateRange: BILLING filters on issueDate, POSTING (and anything
  // else) on postingDate. Both bounds are inclusive.
  def filterByDateRange(documentDetails: Seq[DocumentDetails], dateRange: DateRange): Seq[DocumentDetails] =
    documentDetails.filter { doc =>
      val date = if (dateRange.dateType == dateTypeBilling) doc.issueDate else doc.postingDate
      !date.isBefore(dateRange.dateFrom) && !date.isAfter(dateRange.dateTo)
    }

  private def periodKeyFor(date: LocalDate): String = ReturnPeriod.fromDateInPeriod(date).toPeriodKey

  // An outstanding central assessment (4062) for the given period - submitting the return for that
  // period replaces it with a normal return charge. Cleared assessments and CA interest are untouched.
  def isOutstandingCentralAssessmentFor(periodKey: String)(document: DocumentDetails): Boolean =
    document.documentOutstandingAmount > 0 &&
      document.lineItemDetails.exists { lineItem =>
        lineItem.mainTransaction == centralAssessmentMainTransaction && lineItem.periodKey.contains(periodKey)
      }

  // A central assessment is raised by HMRC when a return has not been filed for a period, so it is
  // shaped like a return charge (a period-based outstanding charge) but with mainTransaction 4062.
  private def outstandingDocument(
    vpdId: String,
    chargeReference: String,
    periodStart: LocalDate,
    netDueDate: LocalDate,
    amount: BigDecimal,
    mainTransaction: String = returnMainTransaction,
    chargeDescription: String = returnChargeDescription,
    documentNumberPrefix: String = returnDocumentNumberPrefix
  ): DocumentDetails = {
    val periodEnd = periodStart.withDayOfMonth(periodStart.lengthOfMonth())
    DocumentDetails(
      documentNumber = s"$documentNumberPrefix${chargeReference.takeRight(11)}",
      documentType = newChargeDocumentType,
      chargeReferenceNumber = Some(chargeReference),
      businessPartnerNumber = s"BP$vpdId",
      contractAccountNumber = s"CA$vpdId",
      contractAccountCategory = "Excise",
      contractObjectNumber = s"CO$vpdId",
      contractObjectType = "ZVPD",
      postingDate = periodEnd,
      issueDate = periodEnd,
      documentTotalAmount = amount,
      documentClearedAmount = BigDecimal(0),
      documentOutstandingAmount = amount,
      lineItemDetails = Seq(LineItemDetails(
        itemNumber = "0001",
        subItemNumber = "001",
        mainTransaction = mainTransaction,
        subTransaction = dutySubTransaction,
        chargeDescription = chargeDescription,
        periodFromDate = periodStart,
        periodToDate = periodEnd,
        periodKey = Some(periodKeyFor(periodStart)),
        netDueDate = netDueDate,
        formBundleNumber = s"FB$chargeReference",
        statisticalKey = "1",
        amount = amount
      ))
    )
  }

  private def clearedDocument(
    vpdId: String,
    chargeReference: String,
    periodStart: LocalDate,
    clearingDate: LocalDate,
    amount: BigDecimal,
    mainTransaction: String = returnMainTransaction,
    chargeDescription: String = returnChargeDescription,
    documentNumberPrefix: String = clearedReturnDocumentNumberPrefix
  ): DocumentDetails = {
    val periodEnd = periodStart.withDayOfMonth(periodStart.lengthOfMonth())
    DocumentDetails(
      documentNumber = s"$documentNumberPrefix${chargeReference.takeRight(11)}",
      documentType = newChargeDocumentType,
      chargeReferenceNumber = Some(chargeReference),
      businessPartnerNumber = s"BP$vpdId",
      contractAccountNumber = s"CA$vpdId",
      contractAccountCategory = "Excise",
      contractObjectNumber = s"CO$vpdId",
      contractObjectType = "ZVPD",
      postingDate = periodEnd,
      issueDate = periodEnd,
      documentTotalAmount = amount,
      documentClearedAmount = amount,
      documentOutstandingAmount = BigDecimal(0),
      lineItemDetails = Seq(LineItemDetails(
        itemNumber = "0001",
        subItemNumber = "001",
        mainTransaction = mainTransaction,
        subTransaction = dutySubTransaction,
        chargeDescription = chargeDescription,
        periodFromDate = periodStart,
        periodToDate = periodEnd,
        periodKey = Some(periodKeyFor(periodStart)),
        netDueDate = periodEnd.plusMonths(1).withDayOfMonth(15),
        formBundleNumber = s"FB$chargeReference",
        statisticalKey = "1",
        amount = amount,
        clearingDate = Some(clearingDate),
        clearingReason = Some(clearingReasonIncomingPayment),
        clearingDocument = Some(s"CD$chargeReference")
      ))
    )
  }

  private def unallocatedDocument(
    vpdId: String,
    documentNumber: String,
    postingDate: LocalDate,
    amount: BigDecimal
  ): DocumentDetails =
    DocumentDetails(
      documentNumber = documentNumber,
      documentType = "Payment on Account",
      chargeReferenceNumber = None,
      businessPartnerNumber = s"BP$vpdId",
      contractAccountNumber = s"CA$vpdId",
      contractAccountCategory = "Excise",
      contractObjectNumber = s"CO$vpdId",
      contractObjectType = "ZVPD",
      postingDate = postingDate,
      issueDate = postingDate,
      documentTotalAmount = amount,
      documentClearedAmount = BigDecimal(0),
      documentOutstandingAmount = amount,
      lineItemDetails = Seq(LineItemDetails(
        itemNumber = "0001",
        subItemNumber = "001",
        mainTransaction = unallocatedMainTransaction,
        subTransaction = "0000",
        chargeDescription = "Payment on Account",
        periodFromDate = postingDate,
        periodToDate = postingDate,
        periodKey = None,
        netDueDate = postingDate.withDayOfMonth(15),
        formBundleNumber = s"FB$documentNumber",
        statisticalKey = "1",
        amount = amount
      ))
    )

  // Interest is charged on an already-overdue payment, so netDueDate is expected to be in the past
  // (matching how a real interest document is only ever raised against an overdue charge).
  private def interestDocument(
    vpdId: String,
    chargeReference: String,
    netDueDate: LocalDate,
    amount: BigDecimal,
    mainTransaction: String = interestMainTransaction,
    chargeDescription: String = interestChargeDescription,
    documentNumberPrefix: String = interestDocumentNumberPrefix
  ): DocumentDetails =
    DocumentDetails(
      documentNumber = s"$documentNumberPrefix${chargeReference.takeRight(11)}",
      documentType = interestDocumentType,
      chargeReferenceNumber = Some(chargeReference),
      businessPartnerNumber = s"BP$vpdId",
      contractAccountNumber = s"CA$vpdId",
      contractAccountCategory = "Excise",
      contractObjectNumber = s"CO$vpdId",
      contractObjectType = "ZVPD",
      postingDate = netDueDate,
      issueDate = netDueDate,
      documentTotalAmount = amount,
      documentClearedAmount = BigDecimal(0),
      documentOutstandingAmount = amount,
      lineItemDetails = Seq(LineItemDetails(
        itemNumber = "0001",
        subItemNumber = "000",
        mainTransaction = mainTransaction,
        subTransaction = interestSubTransaction,
        chargeDescription = chargeDescription,
        periodFromDate = netDueDate,
        periodToDate = netDueDate,
        periodKey = Some(periodKeyFor(netDueDate)),
        netDueDate = netDueDate,
        formBundleNumber = s"FB$chargeReference",
        statisticalKey = "1",
        amount = amount
      ))
    )

  // Represents a partially paid charge - a single document with multiple line items showing
  // both the outstanding amount and the cleared payment as separate line items.
  private def partiallyPaidDocument(
    vpdId: String,
    chargeReference: String,
    periodStart: LocalDate,
    netDueDate: LocalDate,
    totalAmount: BigDecimal,
    paidAmount: BigDecimal,
    clearingDate: LocalDate,
    clearingDocument: String
  ): DocumentDetails = {
    val periodEnd = periodStart.withDayOfMonth(periodStart.lengthOfMonth())
    val outstandingAmount = totalAmount - paidAmount
    
    DocumentDetails(
      documentNumber = s"1${chargeReference.takeRight(11)}",
      documentType = newChargeDocumentType,
      chargeReferenceNumber = Some(chargeReference),
      businessPartnerNumber = s"BP$vpdId",
      contractAccountNumber = s"CA$vpdId",
      contractAccountCategory = "Excise",
      contractObjectNumber = s"CO$vpdId",
      contractObjectType = "ZVPD",
      postingDate = periodEnd,
      issueDate = periodEnd,
      documentTotalAmount = totalAmount,
      documentClearedAmount = paidAmount,
      documentOutstandingAmount = outstandingAmount,
      lineItemDetails = Seq(
        // Line item for outstanding amount
        LineItemDetails(
          itemNumber = "0001",
          subItemNumber = "000",
          mainTransaction = returnMainTransaction,
          subTransaction = dutySubTransaction,
          chargeDescription = "VPD Return",
          periodFromDate = periodStart,
          periodToDate = periodEnd,
          periodKey = Some(periodKeyFor(periodStart)),
          netDueDate = netDueDate,
          formBundleNumber = s"FB$chargeReference",
          statisticalKey = "1",
          amount = outstandingAmount
        ),
        // Line item for cleared payment (negative amount)
        LineItemDetails(
          itemNumber = "0001",
          subItemNumber = "001",
          mainTransaction = returnMainTransaction,
          subTransaction = dutySubTransaction,
          chargeDescription = "VPD Return",
          periodFromDate = periodStart,
          periodToDate = periodEnd,
          periodKey = Some(periodKeyFor(periodStart)),
          netDueDate = netDueDate,
          formBundleNumber = s"FB$chargeReference",
          statisticalKey = "1",
          amount = -paidAmount,
          clearingDate = Some(clearingDate),
          clearingReason = Some(clearingReasonIncomingPayment),
          clearingDocument = Some(clearingDocument)
        )
      )
    )
  }

  def outstandingOnly(vpdId: String): FinancialDataState = {
    val today = LocalDate.now()
    FinancialDataState(
      vpdId = vpdId,
      noDataIdentified = false,
      documentDetails = Seq(
        outstandingDocument(vpdId, "XMVPD0000000001", today.minusMonths(1), today.plusMonths(1).withDayOfMonth(15), BigDecimal("500.00")),
        outstandingDocument(vpdId, "XMVPD0000000002", today.minusMonths(2), today.minusMonths(1).withDayOfMonth(15), BigDecimal("250.00"))
      ),
      lastUpdated = Instant.now()
    )
  }

  def withUnallocated(vpdId: String): FinancialDataState = {
    val today = LocalDate.now()
    FinancialDataState(
      vpdId = vpdId,
      noDataIdentified = false,
      documentDetails = Seq(
        outstandingDocument(vpdId, "XMVPD0000000003", today.minusMonths(1), today.plusMonths(1).withDayOfMonth(15), BigDecimal("500.00")),
        unallocatedDocument(vpdId, "3000000000001", today.minusDays(5), BigDecimal("150.00"))
      ),
      lastUpdated = Instant.now()
    )
  }

  def clearedOnly(vpdId: String): FinancialDataState = {
    val today = LocalDate.now()
    FinancialDataState(
      vpdId = vpdId,
      noDataIdentified = false,
      documentDetails = Seq(
        clearedDocument(vpdId, "XMVPD0000000004", today.minusMonths(2), today.minusMonths(1).plusDays(9), BigDecimal("750.00"))
      ),
      lastUpdated = Instant.now()
    )
  }

  def mixed(vpdId: String): FinancialDataState = {
    val today = LocalDate.now()
    FinancialDataState(
      vpdId = vpdId,
      noDataIdentified = false,
      documentDetails = Seq(
        outstandingDocument(vpdId, "XMVPD0000000005", today.minusMonths(1), today.plusMonths(1).withDayOfMonth(15), BigDecimal("500.00")),
        unallocatedDocument(vpdId, "3000000000002", today.minusDays(5), BigDecimal("150.00")),
        clearedDocument(vpdId, "XMVPD0000000006", today.minusMonths(2), today.minusMonths(1).plusDays(9), BigDecimal("750.00"))
      ),
      lastUpdated = Instant.now()
    )
  }

  // An overdue original charge plus its late payment interest, raised as a separate document with
  // its own charge reference and mainTransaction 4061 - proves the "Late payment interest" heading
  // renders for the interest row while the original charge keeps the normal payment heading.
  def interestPayment(vpdId: String): FinancialDataState = {
    val today = LocalDate.now()
    FinancialDataState(
      vpdId = vpdId,
      noDataIdentified = false,
      documentDetails = Seq(
        outstandingDocument(vpdId, "XMVPD0000000007", today.minusMonths(3), today.minusMonths(2).withDayOfMonth(15), BigDecimal("10000.00")),
        interestDocument(vpdId, "XIVPD0000000001", today.minusMonths(1).withDayOfMonth(15), BigDecimal("200.00"))
      ),
      lastUpdated = Instant.now()
    )
  }

  def centralAssessment(vpdId: String): FinancialDataState = {
    val today = LocalDate.now()
    FinancialDataState(
      vpdId = vpdId,
      noDataIdentified = false,
      documentDetails = Seq(
        outstandingDocument(
          vpdId                = vpdId,
          chargeReference      = "XCVPD0000000001",
          periodStart          = today.minusMonths(1),
          netDueDate           = today.plusMonths(1).withDayOfMonth(15),
          amount               = BigDecimal("3000.00"),
          mainTransaction      = centralAssessmentMainTransaction,
          chargeDescription    = centralAssessmentChargeDescription,
          documentNumberPrefix = centralAssessmentDocumentNumberPrefix
        ),
        outstandingDocument(vpdId, "XMVPD0000000019", today.minusMonths(1), today.plusMonths(1).withDayOfMonth(15), BigDecimal("500.00"))
      ),
      lastUpdated = Instant.now()
    )
  }

  private val obligationCentralAssessmentChargeReferencePrefix = "XCVPD"
  private val obligationCentralAssessmentChargeReferenceDigits = 10
  private val obligationCentralAssessmentAmount = BigDecimal("3000.00")

  def overdueOpenObligations(obligationState: ObligationState, today: LocalDate): Seq[ObligationDetails] =
    obligationState.obligations
      .flatMap(_.obligationDetails)
      .filter { obligation =>
        obligation.openOrFulfilledStatus == ObligationStatus.O.toString && obligation.iCDueDate.isBefore(today)
      }
      .sortBy(_.iCFromDate)

  // One overdue central assessment (mainTransaction 4062) per overdue open obligation, using the
  // obligation's period so the frontend links each charge to the return it stands in for. With no
  // overdue obligations there is nothing to assess, so this returns the "No Data Identified" state.
  def centralAssessmentsForObligations(vpdId: String, overdueObligations: Seq[ObligationDetails]): FinancialDataState =
    if (overdueObligations.isEmpty) {
      noData(vpdId)
    } else {
      FinancialDataState(
        vpdId = vpdId,
        noDataIdentified = false,
        documentDetails = overdueObligations.zipWithIndex.map { case (obligation, index) =>
          val sequence = (index + 1).toString.reverse.padTo(obligationCentralAssessmentChargeReferenceDigits, '0').reverse
          outstandingDocument(
            vpdId                = vpdId,
            chargeReference      = s"$obligationCentralAssessmentChargeReferencePrefix$sequence",
            periodStart          = obligation.iCFromDate,
            netDueDate           = obligation.iCDueDate,
            amount               = obligationCentralAssessmentAmount,
            mainTransaction      = centralAssessmentMainTransaction,
            chargeDescription    = centralAssessmentChargeDescription,
            documentNumberPrefix = centralAssessmentDocumentNumberPrefix
          )
        },
        lastUpdated = Instant.now()
      )
    }

  // Central assessment interest (mainTransaction 4063) is only raised once the late central assessment
  // has been paid, so the central assessment it was charged on appears as a cleared payment and only the
  // interest is outstanding - lets the frontend render the interest row with the paid charge in cleared.
  def centralAssessmentInterest(vpdId: String): FinancialDataState = {
    val today = LocalDate.now()
    FinancialDataState(
      vpdId = vpdId,
      noDataIdentified = false,
      documentDetails = Seq(
        clearedDocument(
          vpdId                = vpdId,
          chargeReference      = "XCVPD0000000002",
          periodStart          = today.minusMonths(3),
          clearingDate         = today.minusMonths(1).withDayOfMonth(10),
          amount               = BigDecimal("3000.00"),
          mainTransaction      = centralAssessmentMainTransaction,
          chargeDescription    = centralAssessmentChargeDescription,
          documentNumberPrefix = clearedCentralAssessmentDocumentNumberPrefix
        ),
        interestDocument(
          vpdId                = vpdId,
          chargeReference      = "XKVPD0000000001",
          netDueDate           = today.minusMonths(1).withDayOfMonth(15),
          amount               = BigDecimal("150.00"),
          mainTransaction      = centralAssessmentInterestMainTransaction,
          chargeDescription    = centralAssessmentInterestChargeDescription,
          documentNumberPrefix = centralAssessmentInterestDocumentNumberPrefix
        )
      ),
      lastUpdated = Instant.now()
    )
  }

  // Reproduces the real ETMP 422/code-018 "No Data Identified" business response - used both
  // as an explicit test-only scenario and to model any of the AC's empty-section cases.
  def noData(vpdId: String): FinancialDataState =
    FinancialDataState(
      vpdId = vpdId,
      noDataIdentified = true,
      documentDetails = Seq.empty,
      lastUpdated = Instant.now()
    )

  def defaultData(vpdId: String): FinancialDataState = mixed(vpdId)

  // BTA summary tile scenarios - a single outstanding charge, not yet due.
  def singleOutstanding(vpdId: String): FinancialDataState = {
    val today = LocalDate.now()
    FinancialDataState(
      vpdId = vpdId,
      noDataIdentified = false,
      documentDetails = Seq(
        outstandingDocument(vpdId, "XMVPD0000000010", today.minusMonths(1), today.plusMonths(1).withDayOfMonth(15), BigDecimal("4574.84"))
      ),
      lastUpdated = Instant.now()
    )
  }

  // BTA summary tile scenario - a single outstanding charge whose due date has already passed.
  // The Payments schema itself has no separate "overdue" flag - this scenario exists to prove the
  // aggregation logic correctly includes overdue amounts in the totalised balance.
  def overdueBalance(vpdId: String): FinancialDataState = {
    val today = LocalDate.now()
    FinancialDataState(
      vpdId = vpdId,
      noDataIdentified = false,
      documentDetails = Seq(
        outstandingDocument(vpdId, "XMVPD0000000011", today.minusMonths(3), today.minusMonths(2).withDayOfMonth(15), BigDecimal("1200.00"))
      ),
      lastUpdated = Instant.now()
    )
  }

  // BTA summary tile scenario - only an unallocated payment on account, no outstanding charges,
  // so calculateTotalisation nets out to a negative (credit) balance.
  def creditBalance(vpdId: String): FinancialDataState = {
    val today = LocalDate.now()
    FinancialDataState(
      vpdId = vpdId,
      noDataIdentified = false,
      documentDetails = Seq(
        unallocatedDocument(vpdId, "3000000000099", today.minusDays(5), BigDecimal("325.50"))
      ),
      lastUpdated = Instant.now()
    )
  }

  // BTA summary tile scenario - nothing owed. Reuses clearedOnly, which already nets to a zero balance.
  def nothingOwed(vpdId: String): FinancialDataState = clearedOnly(vpdId)

  // Overpayment scenario - £66,000 charge fully cleared by £70,000 payment, with £4,000 overpayment
  // appearing as a separate Payment on Account document.
  def overpaymentWithPaymentOnAccount(vpdId: String): FinancialDataState = {
    val periodStart = LocalDate.now().minusMonths(1).withDayOfMonth(1)
    val clearingDate = periodStart.plusMonths(1).withDayOfMonth(10)
    
    FinancialDataState(
      vpdId = vpdId,
      noDataIdentified = false,
      documentDetails = Seq(
        clearedDocument(
          vpdId = vpdId,
          chargeReference = "XMVPD0000000013",
          periodStart = periodStart,
          clearingDate = clearingDate,
          amount = BigDecimal("66000.00")
        ),
        unallocatedDocument(
          vpdId = vpdId,
          documentNumber = "3000000000100",
          postingDate = clearingDate,
          amount = BigDecimal("4000.00")
        )
      ),
      lastUpdated = Instant.now()
    )
  }

  // Partially paid charge - £10,000 return with £3,000 paid, £7,000 outstanding.
  // Demonstrates a single document with multiple line items representing both the outstanding
  // balance and the cleared payment portion.
  def partiallyPaid(vpdId: String): FinancialDataState = {
    val periodStart = LocalDate.of(2026, 10, 1)
    val netDueDate = LocalDate.of(2026, 11, 15)
    val clearingDate = LocalDate.of(2026, 11, 4)
    
    FinancialDataState(
      vpdId = vpdId,
      noDataIdentified = false,
      documentDetails = Seq(
        partiallyPaidDocument(
          vpdId = vpdId,
          chargeReference = "XMVPD0000000012",
          periodStart = periodStart,
          netDueDate = netDueDate,
          totalAmount = BigDecimal("10000.00"),
          paidAmount = BigDecimal("3000.00"),
          clearingDate = clearingDate,
          clearingDocument = "719283701921"
        )
      ),
      lastUpdated = Instant.now()
    )
  }

  // A normal outstanding charge alongside a negative outstanding charge (e.g. an amended return
  // reducing duty) - proves the frontend renders the negative one as a "Refund" row.
  def refund(vpdId: String): FinancialDataState = {
    val today = LocalDate.now()
    FinancialDataState(
      vpdId = vpdId,
      noDataIdentified = false,
      documentDetails = Seq(
        outstandingDocument(vpdId, "XMVPD0000000013", today.minusMonths(1), today.plusMonths(1).withDayOfMonth(15), BigDecimal("500.00")),
        outstandingDocument(vpdId, "XMVPD0000000014", today.minusMonths(2), today.minusMonths(1).withDayOfMonth(15), BigDecimal("-2577.44"))
      ),
      lastUpdated = Instant.now()
    )
  }

  // Three documents inside and three outside the 12-month (today - 1 year -> today) window that
  // vaping-duty-finance requests by default, including either side of the window start boundary.
  // Only the inside documents (£500 outstanding, £750 cleared, £100 unallocated) should be returned.
  // Dates are fixed when the scenario is set, so querying on a later day drops the boundary document.
  def dateRangeFiltering(vpdId: String): FinancialDataState = {
    val today = LocalDate.now()
    val windowStart = today.minusYears(1)
    val insideClearedPeriodStart = today.minusMonths(3)
    val outsideClearedPeriodStart = today.minusMonths(15)
    FinancialDataState(
      vpdId = vpdId,
      noDataIdentified = false,
      documentDetails = Seq(
        // Inside the window
        outstandingDocument(vpdId, "XMVPD0000000015", today.minusMonths(1), today.plusMonths(1).withDayOfMonth(15), BigDecimal("500.00")),
        clearedDocument(vpdId, "XMVPD0000000016", insideClearedPeriodStart, insideClearedPeriodStart.plusMonths(1).withDayOfMonth(10), BigDecimal("750.00")),
        unallocatedDocument(vpdId, "3000000000101", windowStart, BigDecimal("100.00")),
        // Outside the window
        unallocatedDocument(vpdId, "3000000000102", windowStart.minusDays(1), BigDecimal("333.33")),
        clearedDocument(vpdId, "XMVPD0000000017", outsideClearedPeriodStart, outsideClearedPeriodStart.plusMonths(1).withDayOfMonth(10), BigDecimal("1111.11")),
        outstandingDocument(vpdId, "XMVPD0000000018", today.minusMonths(18), today.minusMonths(17).withDayOfMonth(15), BigDecimal("2222.22"))
      ),
      lastUpdated = Instant.now()
    )
  }

  private def nonVpdPaymentDocument(
    vpdId: String,
    chargeReference: String,
    postingDate: LocalDate,
    netDueDate: LocalDate,
    outstandingAmount: BigDecimal,
    clearedAmount: BigDecimal,
    clearingDate: Option[LocalDate]
  ): DocumentDetails = {
    val totalAmount = outstandingAmount + clearedAmount
    DocumentDetails(
      documentNumber = s"$allTransactionTypesDocumentNumberPrefix${chargeReference.takeRight(11)}",
      documentType = newChargeDocumentType,
      chargeReferenceNumber = Some(chargeReference),
      businessPartnerNumber = s"BP$vpdId",
      contractAccountNumber = s"CA$vpdId",
      contractAccountCategory = "Excise",
      contractObjectNumber = s"CO$vpdId",
      contractObjectType = nonVpdContractObjectType,
      postingDate = postingDate,
      issueDate = postingDate,
      documentTotalAmount = totalAmount,
      documentClearedAmount = clearedAmount,
      documentOutstandingAmount = outstandingAmount,
      lineItemDetails = Seq(LineItemDetails(
        itemNumber = "0001",
        subItemNumber = "001",
        mainTransaction = unallocatedMainTransaction,
        subTransaction = nonVpdPaymentSubTransaction,
        chargeDescription = nonVpdPaymentChargeDescription,
        periodFromDate = postingDate,
        periodToDate = postingDate,
        periodKey = None,
        netDueDate = netDueDate,
        formBundleNumber = s"FB$chargeReference",
        statisticalKey = "1",
        amount = totalAmount,
        clearingDate = clearingDate,
        clearingReason = clearingDate.map(_ => clearingReasonIncomingPayment),
        clearingDocument = clearingDate.map(_ => s"CD$chargeReference")
      ))
    )
  }

  // Every row the view payments page can show: each main transaction type outstanding and cleared, both
  // payment statuses, a repayment, a part paid charge (an outstanding row and a cleared row) and a VPD
  // payment on account. It also has an outstanding and a cleared non-VPD payment on account, which
  // vaping-duty-finance drops, so neither should appear on the page.
  // Every document is issued within the 12-month window vaping-duty-finance requests.
  def allTransactionTypes(vpdId: String): FinancialDataState = {
    val today = LocalDate.now()
    val notYetDue = today.plusMonths(1).withDayOfMonth(15)
    val overdue = today.minusMonths(1).withDayOfMonth(15)
    val clearedOn = today.minusMonths(1).withDayOfMonth(10)
    FinancialDataState(
      vpdId = vpdId,
      noDataIdentified = false,
      documentDetails = Seq(
        // Outstanding
        outstandingDocument(vpdId, "XAVPD0000000001", today.minusMonths(1), notYetDue, BigDecimal("500.00")),
        outstandingDocument(vpdId, "XAVPD0000000002", today.minusMonths(3), overdue, BigDecimal("1200.00")),
        interestDocument(vpdId, "XAVPD0000000003", overdue, BigDecimal("45.20")),
        outstandingDocument(
          vpdId                = vpdId,
          chargeReference      = "XAVPD0000000004",
          periodStart          = today.minusMonths(2),
          netDueDate           = notYetDue,
          amount               = BigDecimal("3000.00"),
          mainTransaction      = centralAssessmentMainTransaction,
          chargeDescription    = centralAssessmentChargeDescription,
          documentNumberPrefix = centralAssessmentDocumentNumberPrefix
        ),
        interestDocument(
          vpdId                = vpdId,
          chargeReference      = "XAVPD0000000005",
          netDueDate           = overdue,
          amount               = BigDecimal("150.00"),
          mainTransaction      = centralAssessmentInterestMainTransaction,
          chargeDescription    = centralAssessmentInterestChargeDescription,
          documentNumberPrefix = centralAssessmentInterestDocumentNumberPrefix
        ),
        nonVpdPaymentDocument(vpdId, "XAVPD0000000006", today.minusMonths(1), notYetDue, BigDecimal("250.00"), BigDecimal(0), None),
        outstandingDocument(vpdId, "XAVPD0000000007", today.minusMonths(2), overdue, BigDecimal("-320.50")),
        // Part paid - shows as both an outstanding and a cleared return
        partiallyPaidDocument(
          vpdId            = vpdId,
          chargeReference  = "XAVPD0000000008",
          periodStart      = today.minusMonths(2).withDayOfMonth(1),
          netDueDate       = notYetDue,
          totalAmount      = BigDecimal("2000.00"),
          paidAmount       = BigDecimal("800.00"),
          clearingDate     = clearedOn,
          clearingDocument = "CDXAVPD0000000008"
        ),
        // VPD payment on account - waiting to be matched
        unallocatedDocument(vpdId, "3000000000200", today.minusDays(5), BigDecimal("400.00")),
        // Cleared
        clearedDocument(vpdId, "XAVPD0000000010", today.minusMonths(3), clearedOn, BigDecimal("750.00")),
        clearedDocument(
          vpdId                = vpdId,
          chargeReference      = "XAVPD0000000011",
          periodStart          = today.minusMonths(4),
          clearingDate         = clearedOn,
          amount               = BigDecimal("60.00"),
          mainTransaction      = interestMainTransaction,
          chargeDescription    = interestChargeDescription,
          documentNumberPrefix = interestDocumentNumberPrefix
        ),
        clearedDocument(
          vpdId                = vpdId,
          chargeReference      = "XAVPD0000000012",
          periodStart          = today.minusMonths(4),
          clearingDate         = clearedOn,
          amount               = BigDecimal("2800.00"),
          mainTransaction      = centralAssessmentMainTransaction,
          chargeDescription    = centralAssessmentChargeDescription,
          documentNumberPrefix = clearedCentralAssessmentDocumentNumberPrefix
        ),
        clearedDocument(
          vpdId                = vpdId,
          chargeReference      = "XAVPD0000000013",
          periodStart          = today.minusMonths(4),
          clearingDate         = clearedOn,
          amount               = BigDecimal("120.00"),
          mainTransaction      = centralAssessmentInterestMainTransaction,
          chargeDescription    = centralAssessmentInterestChargeDescription,
          documentNumberPrefix = centralAssessmentInterestDocumentNumberPrefix
        ),
        nonVpdPaymentDocument(vpdId, "XAVPD0000000014", today.minusMonths(2), overdue, BigDecimal(0), BigDecimal("300.00"), Some(clearedOn))
      ),
      lastUpdated = Instant.now()
    )
  }

  // Fixed VPD IDs for the BTA summary tile payments scenarios, seeded at startup (see StartupSeeder).
  // Digits 1-5 and 8 are reserved by the returns/obligations error-simulation and sample-obligations
  // sets (see README.md), so these use the remaining unused digits.
  val singleOutstandingVpdId = "GBWK0900906WK"
  val overdueBalanceVpdId    = "GBWK0900907WK"
  val creditBalanceVpdId     = "GBWK0900909WK"
  val nothingOwedVpdId       = "GBWK0900900WK"

  def sampleFinancialDataScenarios: Seq[FinancialDataState] = Seq(
    singleOutstanding(singleOutstandingVpdId),
    overdueBalance(overdueBalanceVpdId),
    creditBalance(creditBalanceVpdId),
    nothingOwed(nothingOwedVpdId)
  )

  /**
   * Generates financial data from a submitted return.
   * Creates an outstanding payment document matching the return's charge reference and amounts.
   * 
   * @param submission The return submission to generate financial data from
   * @return FinancialDataState with a single outstanding document, or appended to existing documents
   */
  def fromReturnSubmission(submission: ReturnSubmission): FinancialDataState = {
    
    val returnPeriod = ReturnPeriod.fromPeriodKey(submission.periodKey)
      .getOrElse(throw new IllegalArgumentException(s"Invalid period key: ${submission.periodKey}"))
    val periodStart = returnPeriod.periodFromDate()
    val periodEnd = periodStart.withDayOfMonth(periodStart.lengthOfMonth())
    val netDueDate = periodEnd.plusMonths(1).withDayOfMonth(15)
    val amount = submission.submittedReturn.totalDutyDue.totalDue
    
    val chargeRef = submission.chargeReference.getOrElse(
      throw new IllegalArgumentException("Cannot generate financial data for submission without charge reference")
    )
    
    val document = outstandingDocument(
      vpdId = submission.vpdId,
      chargeReference = chargeRef,
      periodStart = periodStart,
      netDueDate = netDueDate,
      amount = amount
    )
    
    FinancialDataState(
      vpdId = submission.vpdId,
      noDataIdentified = false,
      documentDetails = Seq(document),
      lastUpdated = Instant.now()
    )
  }
}
