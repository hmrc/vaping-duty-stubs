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

import org.scalatest.OptionValues
import org.scalatest.freespec.AnyFreeSpec
import org.scalatest.matchers.must.Matchers
import uk.gov.hmrc.vapingdutystubs.models.ReturnPeriod
import uk.gov.hmrc.vapingdutystubs.models.financialdata.{DateRange, DocumentDetails}
import uk.gov.hmrc.vapingdutystubs.models.obligations.{Identification, ObligationDetails, ObligationItem, ObligationState, ObligationStatus}

import java.time.LocalDate

class FinancialDataStubDataSpec extends AnyFreeSpec with Matchers with OptionValues {

  private val vpdId = "GBWK0000006WK"

  private val centralAssessmentMainTransaction = "4062"
  private val centralAssessmentChargeDescription = "VPD Central Assessment"
  private val centralAssessmentChargeReference = "XCVPD0000000001"
  private val centralAssessmentAmount = BigDecimal("3000.00")
  private val centralAssessmentBalance = BigDecimal("3500.00")

  private val interestChargeDescription = "Vaping Duty Return Interest"
  private val interestDocumentType = "Interest Document"
  private val centralAssessmentInterestMainTransaction = "4063"
  private val centralAssessmentInterestChargeDescription = "Vaping Duty Central Assessment Interest"
  private val centralAssessmentWithInterestChargeReference = "XCVPD0000000002"
  private val centralAssessmentInterestChargeReference = "XKVPD0000000001"
  private val centralAssessmentInterestAmount = BigDecimal("150.00")
  private val clearingReasonIncomingPayment = "01"

  private val returnMainTransaction = "4060"
  private val interestMainTransaction = "4061"
  private val paymentOnAccountMainTransaction = "0060"
  private val vpdContractObjectType = "ZVPD"

  "FinancialDataStubData" - {
    "singleOutstanding must produce a single positive-balance outstanding charge" in {
      val state = FinancialDataStubData.singleOutstanding(vpdId)
      val totalisation = FinancialDataStubData.calculateTotalisation(state.documentDetails).value.regimeTotalisation.value

      state.noDataIdentified mustBe false
      state.documentDetails.flatMap(_.chargeReferenceNumber) must have size 1
      totalisation.totalAccountBalance.value must be > BigDecimal(0)
    }

    "overdueBalance must produce a positive balance from an overdue charge" in {
      val state = FinancialDataStubData.overdueBalance(vpdId)
      val totalisation = FinancialDataStubData.calculateTotalisation(state.documentDetails).value.regimeTotalisation.value

      totalisation.totalAccountOverdue mustBe defined
      totalisation.totalAccountBalance.value must be > BigDecimal(0)
    }

    "creditBalance must produce a negative net balance" in {
      val state = FinancialDataStubData.creditBalance(vpdId)
      val totalisation = FinancialDataStubData.calculateTotalisation(state.documentDetails).value.regimeTotalisation.value

      totalisation.totalAccountCredit mustBe defined
      totalisation.totalAccountBalance.value must be < BigDecimal(0)
    }

    "nothingOwed must produce a zero balance" in {
      val state = FinancialDataStubData.nothingOwed(vpdId)
      val totalisation = FinancialDataStubData.calculateTotalisation(state.documentDetails).value.regimeTotalisation.value

      totalisation.totalAccountBalance mustBe Some(BigDecimal(0))
    }

    "interestPayment must produce an overdue original charge and an overdue interest charge with mainTransaction 4061" in {
      val state = FinancialDataStubData.interestPayment(vpdId)
      val totalisation = FinancialDataStubData.calculateTotalisation(state.documentDetails).value.regimeTotalisation.value

      state.documentDetails must have size 2

      val interestLineItems = state.documentDetails.flatMap(_.lineItemDetails).filter(_.mainTransaction == "4061")
      interestLineItems must have size 1
      interestLineItems.head.netDueDate.isBefore(java.time.LocalDate.now()) mustBe true
      interestLineItems.head.chargeDescription mustBe interestChargeDescription

      totalisation.totalAccountOverdue.value mustBe BigDecimal("10200.00")
    }

    "centralAssessmentInterest" - {
      val state = FinancialDataStubData.centralAssessmentInterest(vpdId)

      def documentsWith(mainTransaction: String) =
        state.documentDetails.filter(_.lineItemDetails.exists(_.mainTransaction == mainTransaction))

      "must produce a paid central assessment charge and the interest charged on it" in {
        state.vpdId mustBe vpdId
        state.noDataIdentified mustBe false
        state.documentDetails must have size 2
        documentsWith(centralAssessmentMainTransaction) must have size 1
        documentsWith(centralAssessmentInterestMainTransaction) must have size 1
      }

      "must produce a cleared central assessment document with mainTransaction 4062" in {
        val document = documentsWith(centralAssessmentMainTransaction).head
        val lineItem = document.lineItemDetails.head

        document.chargeReferenceNumber mustBe Some(centralAssessmentWithInterestChargeReference)
        document.documentTotalAmount mustBe centralAssessmentAmount
        document.documentClearedAmount mustBe centralAssessmentAmount
        document.documentOutstandingAmount mustBe BigDecimal(0)
        document.lineItemDetails must have size 1
        lineItem.chargeDescription mustBe centralAssessmentChargeDescription
        lineItem.clearingDate.value.isBefore(LocalDate.now()) mustBe true
        lineItem.clearingReason mustBe Some(clearingReasonIncomingPayment)
      }

      "must produce an overdue central assessment interest document with mainTransaction 4063" in {
        val document = documentsWith(centralAssessmentInterestMainTransaction).head
        val lineItem = document.lineItemDetails.head

        document.chargeReferenceNumber mustBe Some(centralAssessmentInterestChargeReference)
        document.documentType mustBe interestDocumentType
        document.documentTotalAmount mustBe centralAssessmentInterestAmount
        document.documentClearedAmount mustBe BigDecimal(0)
        document.documentOutstandingAmount mustBe centralAssessmentInterestAmount
        document.lineItemDetails must have size 1
        lineItem.chargeDescription mustBe centralAssessmentInterestChargeDescription
        lineItem.amount mustBe centralAssessmentInterestAmount
        lineItem.netDueDate.isBefore(LocalDate.now()) mustBe true
      }

      "must not reuse a document number or charge reference across the two documents" in {
        state.documentDetails.map(_.documentNumber).distinct must have size 2
        state.documentDetails.flatMap(_.chargeReferenceNumber).distinct must have size 2
      }

      "must produce an overdue balance of only the interest, as the central assessment has been paid" in {
        val totalisation = FinancialDataStubData.calculateTotalisation(state.documentDetails).value.regimeTotalisation.value

        totalisation.totalAccountOverdue mustBe Some(centralAssessmentInterestAmount)
        totalisation.totalAccountNotYetDue mustBe None
        totalisation.totalAccountCredit mustBe None
        totalisation.totalAccountBalance mustBe Some(centralAssessmentInterestAmount)
      }
    }

    "centralAssessment" - {
      val state = FinancialDataStubData.centralAssessment(vpdId)
      val centralAssessmentDocs = state.documentDetails.filter(_.lineItemDetails.exists(_.mainTransaction == centralAssessmentMainTransaction))

      "must produce a central assessment charge and a return charge" in {
        state.vpdId mustBe vpdId
        state.noDataIdentified mustBe false
        state.documentDetails must have size 2
        centralAssessmentDocs must have size 1
      }

      "must produce a central assessment document with mainTransaction 4062" in {
        val document = centralAssessmentDocs.head
        val lineItem = document.lineItemDetails.head

        document.chargeReferenceNumber mustBe Some(centralAssessmentChargeReference)
        document.documentTotalAmount mustBe centralAssessmentAmount
        document.documentClearedAmount mustBe BigDecimal(0)
        document.documentOutstandingAmount mustBe centralAssessmentAmount
        document.lineItemDetails must have size 1
        lineItem.mainTransaction mustBe centralAssessmentMainTransaction
        lineItem.chargeDescription mustBe centralAssessmentChargeDescription
        lineItem.amount mustBe centralAssessmentAmount
      }

      "must not reuse the document number or charge reference of the return charge" in {
        state.documentDetails.map(_.documentNumber).distinct must have size 2
        state.documentDetails.flatMap(_.chargeReferenceNumber).distinct must have size 2
      }

      "must produce a central assessment and a due return in the totalisation" in {
        val totalisation = FinancialDataStubData.calculateTotalisation(state.documentDetails).value.regimeTotalisation.value

        totalisation.totalAccountOverdue mustBe None
        totalisation.totalAccountNotYetDue mustBe Some(centralAssessmentBalance)
        totalisation.totalAccountCredit mustBe None
        totalisation.totalAccountBalance mustBe Some(centralAssessmentBalance)
      }
    }

    "overdueOpenObligations" - {
      val today = LocalDate.of(2024, 6, 11)
      val dueDateDay = 7
      val referenceTypeVpd = "ZVPD"

      def obligation(periodStart: LocalDate, status: ObligationStatus, dueDate: LocalDate): ObligationDetails =
        ObligationDetails(
          openOrFulfilledStatus = status.toString,
          iCFromDate = periodStart,
          iCToDate = periodStart.withDayOfMonth(periodStart.lengthOfMonth()),
          iCDateReceived = None,
          iCDueDate = dueDate,
          periodKey = ReturnPeriod.fromDateInPeriod(periodStart).toPeriodKey
        )

      val overdueOldest = obligation(LocalDate.of(2024, 2, 1), ObligationStatus.O, LocalDate.of(2024, 3, dueDateDay))
      val overdueNewest = obligation(LocalDate.of(2024, 4, 1), ObligationStatus.O, LocalDate.of(2024, 5, dueDateDay))
      val dueToday = obligation(LocalDate.of(2024, 5, 1), ObligationStatus.O, today)
      val fulfilled = obligation(LocalDate.of(2024, 3, 1), ObligationStatus.F, LocalDate.of(2024, 4, dueDateDay))

      val state = ObligationState(
        vpdId = vpdId,
        obligations = Seq(ObligationItem(
          identification = Identification(referenceType = referenceTypeVpd, referenceNumber = vpdId, incomeSourceType = None),
          obligationDetails = Seq(dueToday, overdueNewest, fulfilled, overdueOldest)
        ))
      )

      "must return only open obligations whose due date has passed, oldest period first" in {
        FinancialDataStubData.overdueOpenObligations(state, today) mustBe Seq(overdueOldest, overdueNewest)
      }

      "must return nothing when there are no obligations" in {
        FinancialDataStubData.overdueOpenObligations(state.copy(obligations = Seq.empty), today) mustBe empty
      }

      "centralAssessmentsForObligations" - {
        val overdue = Seq(overdueOldest, overdueNewest)
        val caState = FinancialDataStubData.centralAssessmentsForObligations(vpdId, overdue)
        val lineItems = caState.documentDetails.flatMap(_.lineItemDetails)

        "must produce one outstanding central assessment per overdue obligation" in {
          caState.vpdId mustBe vpdId
          caState.noDataIdentified mustBe false
          caState.documentDetails must have size overdue.size
          lineItems.map(_.mainTransaction).distinct mustBe Seq(centralAssessmentMainTransaction)
          lineItems.map(_.chargeDescription).distinct mustBe Seq(centralAssessmentChargeDescription)
          caState.documentDetails.foreach { document =>
            document.documentTotalAmount mustBe centralAssessmentAmount
            document.documentOutstandingAmount mustBe centralAssessmentAmount
            document.documentClearedAmount mustBe BigDecimal(0)
          }
        }

        "must link each central assessment to its obligation's period and due date" in {
          lineItems.flatMap(_.periodKey) mustBe overdue.map(_.periodKey)
          lineItems.map(_.periodFromDate) mustBe overdue.map(_.iCFromDate)
          lineItems.map(_.periodToDate) mustBe overdue.map(_.iCToDate)
          lineItems.map(_.netDueDate) mustBe overdue.map(_.iCDueDate)
        }

        "must give each central assessment a unique charge reference and document number" in {
          caState.documentDetails.flatMap(_.chargeReferenceNumber).distinct must have size overdue.size
          caState.documentDetails.map(_.documentNumber).distinct must have size overdue.size
        }

        "must be picked up as the outstanding central assessment for each obligation's period" in {
          overdue.foreach { obligation =>
            caState.documentDetails.count(FinancialDataStubData.isOutstandingCentralAssessmentFor(obligation.periodKey)) mustBe 1
          }
        }

        "must return the 'No Data Identified' state when there are no overdue obligations" in {
          val emptyState = FinancialDataStubData.centralAssessmentsForObligations(vpdId, Seq.empty)

          emptyState.noDataIdentified mustBe true
          emptyState.documentDetails mustBe empty
        }
      }
    }

    "sampleFinancialDataScenarios must contain one state per fixed VPD ID" in {
      val states = FinancialDataStubData.sampleFinancialDataScenarios

      states.map(_.vpdId) must contain theSameElementsAs Seq(
        FinancialDataStubData.singleOutstandingVpdId,
        FinancialDataStubData.overdueBalanceVpdId,
        FinancialDataStubData.creditBalanceVpdId,
        FinancialDataStubData.nothingOwedVpdId
      )
    }

    "partiallyPaid must produce a document with correct amounts" in {
      val state = FinancialDataStubData.partiallyPaid(vpdId)
      val document = state.documentDetails.head

      state.noDataIdentified mustBe false
      state.documentDetails must have size 1
      document.documentTotalAmount mustBe BigDecimal("10000.00")
      document.documentClearedAmount mustBe BigDecimal("3000.00")
      document.documentOutstandingAmount mustBe BigDecimal("7000.00")
    }

    "partiallyPaid must have two line items with correct amounts" in {
      val state = FinancialDataStubData.partiallyPaid(vpdId)
      val lineItems = state.documentDetails.head.lineItemDetails

      lineItems must have size 2
      lineItems.head.amount mustBe BigDecimal("7000.00")
      lineItems(1).amount mustBe BigDecimal("-3000.00")
    }

    "partiallyPaid must have clearing details on the cleared line item only" in {
      val state = FinancialDataStubData.partiallyPaid(vpdId)
      val lineItems = state.documentDetails.head.lineItemDetails

      lineItems.head.clearingDate mustBe None
      lineItems.head.clearingReason mustBe None
      lineItems(1).clearingDate mustBe defined
      lineItems(1).clearingReason mustBe Some("01")
      lineItems(1).clearingDocument mustBe Some("719283701921")
    }

    "overpaymentWithPaymentOnAccount must produce two documents" in {
      val state = FinancialDataStubData.overpaymentWithPaymentOnAccount(vpdId)

      state.noDataIdentified mustBe false
      state.documentDetails must have size 2
    }

    "overpaymentWithPaymentOnAccount must have a fully cleared charge of £66,000" in {
      val state = FinancialDataStubData.overpaymentWithPaymentOnAccount(vpdId)
      val clearedCharge = state.documentDetails.head

      clearedCharge.documentType mustBe "TRM New Charge"
      clearedCharge.documentTotalAmount mustBe BigDecimal("66000.00")
      clearedCharge.documentClearedAmount mustBe BigDecimal("66000.00")
      clearedCharge.documentOutstandingAmount mustBe BigDecimal("0.00")
    }

    "overpaymentWithPaymentOnAccount must have a Payment on Account of £4,000" in {
      val state = FinancialDataStubData.overpaymentWithPaymentOnAccount(vpdId)
      val paymentOnAccount = state.documentDetails(1)

      paymentOnAccount.documentType mustBe "Payment on Account"
      paymentOnAccount.documentTotalAmount mustBe BigDecimal("4000.00")
      paymentOnAccount.documentClearedAmount mustBe BigDecimal("0.00")
      paymentOnAccount.documentOutstandingAmount mustBe BigDecimal("4000.00")
    }

    "overpaymentWithPaymentOnAccount must produce a credit balance of £4,000" in {
      val state = FinancialDataStubData.overpaymentWithPaymentOnAccount(vpdId)
      val totalisation = FinancialDataStubData.calculateTotalisation(state.documentDetails).value.regimeTotalisation.value

      totalisation.totalAccountCredit mustBe Some(BigDecimal("4000.00"))
      totalisation.totalAccountBalance mustBe Some(BigDecimal("-4000.00"))
    }

    "refund must produce a positive and a negative outstanding charge" in {
      val state = FinancialDataStubData.refund(vpdId)

      state.noDataIdentified mustBe false
      state.documentDetails must have size 2
      state.documentDetails.head.documentOutstandingAmount mustBe BigDecimal("500.00")
      state.documentDetails(1).documentType mustBe "TRM New Charge"
      state.documentDetails(1).documentOutstandingAmount mustBe BigDecimal("-2577.44")
    }

    "refund must produce a credit balance of £2,077.44" in {
      val state = FinancialDataStubData.refund(vpdId)
      val totalisation = FinancialDataStubData.calculateTotalisation(state.documentDetails).value.regimeTotalisation.value

      totalisation.totalAccountNotYetDue mustBe Some(BigDecimal("500.00"))
      totalisation.totalAccountCredit mustBe Some(BigDecimal("2577.44"))
      totalisation.totalAccountBalance mustBe Some(BigDecimal("-2077.44"))
    }

    "isOutstandingCentralAssessmentFor" - {
      val otherPeriodKey = "00AA"
      val centralAssessmentState = FinancialDataStubData.centralAssessment(vpdId)
      val outstandingCentralAssessment = centralAssessmentState.documentDetails.head
      val returnCharge = centralAssessmentState.documentDetails.last
      val periodKey = outstandingCentralAssessment.lineItemDetails.head.periodKey.value
      val centralAssessmentInterestState = FinancialDataStubData.centralAssessmentInterest(vpdId)
      val clearedCentralAssessment = centralAssessmentInterestState.documentDetails.head
      val centralAssessmentInterest = centralAssessmentInterestState.documentDetails.last

      "must be true for an outstanding central assessment in the period" in {
        FinancialDataStubData.isOutstandingCentralAssessmentFor(periodKey)(outstandingCentralAssessment) mustBe true
      }

      "must be false for an outstanding central assessment in a different period" in {
        FinancialDataStubData.isOutstandingCentralAssessmentFor(otherPeriodKey)(outstandingCentralAssessment) mustBe false
      }

      "must be false for a cleared central assessment" in {
        val clearedPeriodKey = clearedCentralAssessment.lineItemDetails.head.periodKey.value
        FinancialDataStubData.isOutstandingCentralAssessmentFor(clearedPeriodKey)(clearedCentralAssessment) mustBe false
      }

      "must be false for a normal return charge in the period" in {
        val returnPeriodKey = returnCharge.lineItemDetails.head.periodKey.value
        FinancialDataStubData.isOutstandingCentralAssessmentFor(returnPeriodKey)(returnCharge) mustBe false
      }

      "must be false for central assessment interest" in {
        val interestPeriodKey = centralAssessmentInterest.lineItemDetails.head.periodKey.getOrElse(periodKey)
        FinancialDataStubData.isOutstandingCentralAssessmentFor(interestPeriodKey)(centralAssessmentInterest) mustBe false
      }
    }

    "filterByDateRange" - {
      val base = FinancialDataStubData.outstandingOnly(vpdId).documentDetails.head
      val from = LocalDate.of(2025, 11, 25)
      val to = LocalDate.of(2026, 11, 25)

      def doc(posting: LocalDate, issue: LocalDate) = base.copy(postingDate = posting, issueDate = issue)

      "must filter on issueDate for BILLING" in {
        val inside = doc(posting = from.minusDays(10), issue = from.plusDays(1))
        val outside = doc(posting = from.plusDays(1), issue = from.minusDays(10))

        FinancialDataStubData.filterByDateRange(Seq(inside, outside), DateRange("BILLING", from, to)) mustBe Seq(inside)
      }

      "must filter on postingDate for POSTING" in {
        val inside = doc(posting = from.plusDays(1), issue = from.minusDays(10))
        val outside = doc(posting = from.minusDays(10), issue = from.plusDays(1))

        FinancialDataStubData.filterByDateRange(Seq(inside, outside), DateRange("POSTING", from, to)) mustBe Seq(inside)
      }

      "must include documents on both bounds and exclude those either side" in {
        val onFrom = doc(from, from)
        val onTo = doc(to, to)
        val dayBefore = doc(from.minusDays(1), from.minusDays(1))
        val dayAfter = doc(to.plusDays(1), to.plusDays(1))

        FinancialDataStubData.filterByDateRange(Seq(dayBefore, onFrom, onTo, dayAfter), DateRange("BILLING", from, to)) mustBe Seq(onFrom, onTo)
      }

      "must return nothing for no documents" in {
        FinancialDataStubData.filterByDateRange(Seq.empty, DateRange("BILLING", from, to)) mustBe empty
      }
    }

    "dateRangeFiltering" - {
      val state = FinancialDataStubData.dateRangeFiltering(vpdId)
      val today = LocalDate.now()
      val twelveMonths = DateRange("BILLING", today.minusYears(1), today)

      "must store six documents" in {
        state.noDataIdentified mustBe false
        state.documentDetails must have size 6
      }

      "must only keep the three documents inside the 12 month window" in {
        val filtered = FinancialDataStubData.filterByDateRange(state.documentDetails, twelveMonths)

        filtered.map(_.documentTotalAmount) mustBe Seq(BigDecimal("500.00"), BigDecimal("750.00"), BigDecimal("100.00"))
      }

      "must produce a balance of £400 from the filtered documents" in {
        val filtered = FinancialDataStubData.filterByDateRange(state.documentDetails, twelveMonths)
        val totalisation = FinancialDataStubData.calculateTotalisation(filtered).value.regimeTotalisation.value

        totalisation.totalAccountNotYetDue mustBe Some(BigDecimal("500.00"))
        totalisation.totalAccountCredit mustBe Some(BigDecimal("100.00"))
        totalisation.totalAccountBalance mustBe Some(BigDecimal("400.00"))
      }
    }

    "allTransactionTypes" - {
      val state = FinancialDataStubData.allTransactionTypes(vpdId)
      val today = LocalDate.now()
      val twelveMonths = DateRange("BILLING", today.minusYears(1), today)

      def mainTransactionOf(document: DocumentDetails): String = document.lineItemDetails.head.mainTransaction
      def isNonVpdPayment(document: DocumentDetails): Boolean =
        mainTransactionOf(document) == paymentOnAccountMainTransaction && document.contractObjectType != vpdContractObjectType

      val outstanding = state.documentDetails.filter(d => d.documentOutstandingAmount > 0 && d.documentClearedAmount == 0)
      val fullyCleared = state.documentDetails.filter(d => d.documentOutstandingAmount == 0 && d.documentClearedAmount > 0)

      "must store every document as data, not as 'No Data Identified'" in {
        state.vpdId mustBe vpdId
        state.noDataIdentified mustBe false
      }

      Seq(returnMainTransaction, interestMainTransaction, centralAssessmentMainTransaction, centralAssessmentInterestMainTransaction).foreach { code =>
        s"must have an outstanding and a fully cleared document with mainTransaction $code" in {
          outstanding.map(mainTransactionOf) must contain(code)
          fullyCleared.map(mainTransactionOf) must contain(code)
        }
      }

      "must have an outstanding and a fully cleared non-VPD payment on account with a charge reference" in {
        val nonVpdPayments = state.documentDetails.filter(isNonVpdPayment)

        nonVpdPayments.filter(_.documentOutstandingAmount > 0) must have size 1
        nonVpdPayments.filter(_.documentClearedAmount > 0) must have size 1
        nonVpdPayments.flatMap(_.chargeReferenceNumber) must have size 2
      }

      "must have an outstanding return charge that is overdue and one that is not yet due" in {
        val returnDueDates = outstanding.filter(mainTransactionOf(_) == returnMainTransaction).map(_.lineItemDetails.head.netDueDate)

        returnDueDates.exists(_.isBefore(today)) mustBe true
        returnDueDates.exists(_.isAfter(today)) mustBe true
      }

      "must have an outstanding central assessment with a period key and period from date" in {
        val centralAssessment = outstanding.find(mainTransactionOf(_) == centralAssessmentMainTransaction).value.lineItemDetails.head

        centralAssessment.periodKey mustBe defined
        centralAssessment.periodFromDate.isBefore(today) mustBe true
      }

      "must have a repayment, as a negative outstanding return" in {
        state.documentDetails.filter(_.documentOutstandingAmount < 0).map(mainTransactionOf) mustBe Seq(returnMainTransaction)
      }

      "must have a part paid return that is both outstanding and cleared" in {
        val partPaid = state.documentDetails.filter(d => d.documentOutstandingAmount > 0 && d.documentClearedAmount > 0)

        partPaid.map(mainTransactionOf) mustBe Seq(returnMainTransaction)
        partPaid.head.lineItemDetails.flatMap(_.clearingDate) must have size 1
      }

      "must have a VPD payment on account with no charge reference" in {
        val vpdPayments = state.documentDetails.filter { d =>
          mainTransactionOf(d) == paymentOnAccountMainTransaction && d.contractObjectType == vpdContractObjectType
        }

        vpdPayments must have size 1
        vpdPayments.head.chargeReferenceNumber mustBe None
      }

      "must give every fully cleared document a clearing date" in {
        fullyCleared.foreach(_.lineItemDetails.flatMap(_.clearingDate) must not be empty)
      }

      "must keep every document inside the 12 month window vaping-duty-finance requests" in {
        FinancialDataStubData.filterByDateRange(state.documentDetails, twelveMonths) mustBe state.documentDetails
      }

      "must not reuse a document number or charge reference" in {
        val documentNumbers = state.documentDetails.map(_.documentNumber)
        val chargeReferences = state.documentDetails.flatMap(_.chargeReferenceNumber)

        documentNumbers.distinct must have size documentNumbers.size
        chargeReferences.distinct must have size chargeReferences.size
      }
    }
  }
}
