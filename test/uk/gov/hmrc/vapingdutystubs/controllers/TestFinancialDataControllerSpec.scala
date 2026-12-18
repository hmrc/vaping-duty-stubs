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

package uk.gov.hmrc.vapingdutystubs.controllers

import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.{any, eq as eqTo}
import org.mockito.Mockito.{never, reset, verify, when}
import play.api.libs.json.Json
import play.api.mvc.{AnyContentAsJson, Result}
import play.api.test.FakeRequest
import uk.gov.hmrc.vapingdutystubs.base.SpecBase
import uk.gov.hmrc.vapingdutystubs.controllers.testonly.TestFinancialDataController
import uk.gov.hmrc.vapingdutystubs.models.ReturnPeriod
import uk.gov.hmrc.vapingdutystubs.models.financialdata.FinancialDataState
import uk.gov.hmrc.vapingdutystubs.models.obligations.{Identification, ObligationDetails, ObligationItem, ObligationState, ObligationStatus}
import uk.gov.hmrc.vapingdutystubs.repositories.{FinancialDataRepository, ObligationsRepository}

import java.time.LocalDate
import scala.concurrent.Future

class TestFinancialDataControllerSpec extends SpecBase {

  private val SCENARIO_OUTSTANDING_ONLY = "outstanding-only"
  private val SCENARIO_WITH_UNALLOCATED = "with-unallocated"
  private val SCENARIO_CLEARED_ONLY = "cleared-only"
  private val SCENARIO_MIXED = "mixed"
  private val SCENARIO_NONE = "none"
  private val SCENARIO_SINGLE_OUTSTANDING = "single-outstanding"
  private val SCENARIO_OVERDUE_BALANCE = "overdue-balance"
  private val SCENARIO_CREDIT_BALANCE = "credit-balance"
  private val SCENARIO_NOTHING_OWED = "nothing-owed"
  private val SCENARIO_INTEREST_PAYMENT = "interest-payment"
  private val SCENARIO_PARTIALLY_PAID = "partially-paid"
  private val SCENARIO_REFUND = "refund"
  private val SCENARIO_DATE_RANGE_FILTERING = "date-range-filtering"
  private val SCENARIO_CENTRAL_ASSESSMENT = "central-assessment"
  private val SCENARIO_CENTRAL_ASSESSMENT_INTEREST = "central-assessment-interest"
  private val SCENARIO_CENTRAL_ASSESSMENT_FROM_OBLIGATIONS = "central-assessment-from-obligations"
  private val SCENARIO_ALL_TRANSACTION_TYPES = "all-transaction-types"
  private val INVALID_SCENARIO = "invalid-scenario"

  private val CENTRAL_ASSESSMENT_MAIN_TRANSACTION = "4062"
  private val REFERENCE_TYPE_VPD = "ZVPD"
  private val DUE_DATE_DAY = 7
  private val OVERDUE_OBLIGATION_COUNT = 3

  val mockFinancialDataRepository: FinancialDataRepository = mock[FinancialDataRepository]
  val mockObligationsRepository: ObligationsRepository = mock[ObligationsRepository]

  val controller = new TestFinancialDataController(cc, mockFinancialDataRepository, mockObligationsRepository, clock)

  private val today: LocalDate = LocalDate.now(clock)

  private def obligationFor(periodStart: LocalDate, status: ObligationStatus, dueDate: LocalDate): ObligationDetails =
    ObligationDetails(
      openOrFulfilledStatus = status.toString,
      iCFromDate = periodStart,
      iCToDate = periodStart.withDayOfMonth(periodStart.lengthOfMonth()),
      iCDateReceived = None,
      iCDueDate = dueDate,
      periodKey = ReturnPeriod.fromDateInPeriod(periodStart).toPeriodKey
    )

  private def obligationStateWith(details: Seq[ObligationDetails]): ObligationState =
    ObligationState(
      vpdId = vpdId,
      obligations = Seq(ObligationItem(
        identification = Identification(referenceType = REFERENCE_TYPE_VPD, referenceNumber = vpdId, incomeSourceType = None),
        obligationDetails = details
      ))
    )

  private val previousMonthStart: LocalDate = today.minusMonths(1).withDayOfMonth(1)

  // Periods 2, 3 and 4 months back are open with due dates already passed
  private val overdueObligations: Seq[ObligationDetails] = (1 to OVERDUE_OBLIGATION_COUNT).map { monthsBack =>
    val periodStart = previousMonthStart.minusMonths(monthsBack)
    obligationFor(periodStart, ObligationStatus.O, periodStart.plusMonths(1).withDayOfMonth(DUE_DATE_DAY))
  }

  private val notYetDueObligation: ObligationDetails =
    obligationFor(previousMonthStart, ObligationStatus.O, today.plusDays(1))

  private val fulfilledObligation: ObligationDetails = {
    val periodStart = previousMonthStart.minusMonths(OVERDUE_OBLIGATION_COUNT + 1)
    obligationFor(periodStart, ObligationStatus.F, periodStart.plusMonths(1).withDayOfMonth(DUE_DATE_DAY))
  }

  private def capturedFinancialDataState(): FinancialDataState = {
    val captor: ArgumentCaptor[FinancialDataState] = ArgumentCaptor.forClass(classOf[FinancialDataState])
    verify(mockFinancialDataRepository).set(captor.capture())
    captor.getValue
  }

  val testState: FinancialDataState = FinancialDataState(
    vpdId = vpdId,
    noDataIdentified = false,
    documentDetails = Seq.empty,
    lastUpdated = java.time.Instant.now(clock)
  )

  val noDataState: FinancialDataState = testState.copy(noDataIdentified = true)

  override def beforeEach(): Unit = {
    super.beforeEach()
    reset(mockFinancialDataRepository, mockObligationsRepository)
  }

  "TestFinancialDataController" - {

    "setScenario" - {
      Seq(
        SCENARIO_OUTSTANDING_ONLY,
        SCENARIO_WITH_UNALLOCATED,
        SCENARIO_CLEARED_ONLY,
        SCENARIO_MIXED,
        SCENARIO_SINGLE_OUTSTANDING,
        SCENARIO_OVERDUE_BALANCE,
        SCENARIO_CREDIT_BALANCE,
        SCENARIO_NOTHING_OWED,
        SCENARIO_INTEREST_PAYMENT,
        SCENARIO_PARTIALLY_PAID,
        SCENARIO_REFUND,
        SCENARIO_DATE_RANGE_FILTERING,
        SCENARIO_CENTRAL_ASSESSMENT,
        SCENARIO_CENTRAL_ASSESSMENT_INTEREST,
        SCENARIO_ALL_TRANSACTION_TYPES
      ).foreach { scenario =>
        s"must return OK when setting '$scenario' scenario" in {
          when(mockFinancialDataRepository.set(any())).thenReturn(Future.successful(testState))

          val result: Future[Result] = controller.setScenario(vpdId, scenario)(fakeRequest)

          status(result) mustBe OK

          val jsonResponse = contentAsJson(result)
          (jsonResponse \ "message").as[String] must include(scenario)
          (jsonResponse \ "vpdId").as[String] mustBe vpdId
          (jsonResponse \ "scenario").as[String] mustBe scenario
          (jsonResponse \ "noDataIdentified").as[Boolean] mustBe false

          verify(mockFinancialDataRepository).set(any())
        }
      }

      "must return OK with noDataIdentified=true when setting 'none' scenario" in {
        when(mockFinancialDataRepository.set(any())).thenReturn(Future.successful(noDataState))

        val result: Future[Result] = controller.setScenario(vpdId, SCENARIO_NONE)(fakeRequest)

        status(result) mustBe OK

        val jsonResponse = contentAsJson(result)
        (jsonResponse \ "scenario").as[String] mustBe SCENARIO_NONE
        (jsonResponse \ "documentCount").as[Int] mustBe 0
        (jsonResponse \ "noDataIdentified").as[Boolean] mustBe true

        verify(mockFinancialDataRepository).set(any())
      }

      s"'$SCENARIO_CENTRAL_ASSESSMENT_FROM_OBLIGATIONS' scenario" - {
        "must raise one overdue central assessment per overdue open obligation, linked to that obligation's period" in {
          val obligationState = obligationStateWith(Seq(fulfilledObligation, notYetDueObligation) ++ overdueObligations)
          when(mockObligationsRepository.get(eqTo(vpdId))).thenReturn(Future.successful(Some(obligationState)))
          when(mockFinancialDataRepository.set(any())).thenReturn(Future.successful(testState))

          val result: Future[Result] = controller.setScenario(vpdId, SCENARIO_CENTRAL_ASSESSMENT_FROM_OBLIGATIONS)(fakeRequest)

          status(result) mustBe OK

          val jsonResponse = contentAsJson(result)
          (jsonResponse \ "scenario").as[String] mustBe SCENARIO_CENTRAL_ASSESSMENT_FROM_OBLIGATIONS
          (jsonResponse \ "documentCount").as[Int] mustBe OVERDUE_OBLIGATION_COUNT
          (jsonResponse \ "noDataIdentified").as[Boolean] mustBe false

          val storedState = capturedFinancialDataState()
          val lineItems = storedState.documentDetails.flatMap(_.lineItemDetails)

          storedState.vpdId mustBe vpdId
          storedState.documentDetails must have size OVERDUE_OBLIGATION_COUNT
          lineItems.map(_.mainTransaction).distinct mustBe Seq(CENTRAL_ASSESSMENT_MAIN_TRANSACTION)
          lineItems.flatMap(_.periodKey) must contain theSameElementsAs overdueObligations.map(_.periodKey)
          lineItems.forall(_.netDueDate.isBefore(today)) mustBe true
          storedState.documentDetails.flatMap(_.chargeReferenceNumber).distinct must have size OVERDUE_OBLIGATION_COUNT
          verify(mockObligationsRepository, never()).set(any())
        }

        "must store the 'No Data Identified' state when no open obligation is overdue" in {
          val obligationState = obligationStateWith(Seq(fulfilledObligation, notYetDueObligation))
          when(mockObligationsRepository.get(eqTo(vpdId))).thenReturn(Future.successful(Some(obligationState)))
          when(mockFinancialDataRepository.set(any())).thenReturn(Future.successful(noDataState))

          val result: Future[Result] = controller.setScenario(vpdId, SCENARIO_CENTRAL_ASSESSMENT_FROM_OBLIGATIONS)(fakeRequest)

          status(result) mustBe OK

          val jsonResponse = contentAsJson(result)
          (jsonResponse \ "documentCount").as[Int] mustBe 0
          (jsonResponse \ "noDataIdentified").as[Boolean] mustBe true

          val storedState = capturedFinancialDataState()
          storedState.noDataIdentified mustBe true
          storedState.documentDetails mustBe empty
        }

        "must generate and store default obligations when none are stored for the VPD ID" in {
          when(mockObligationsRepository.get(eqTo(vpdId))).thenReturn(Future.successful(None))
          when(mockObligationsRepository.set(any())).thenAnswer(invocation => Future.successful(invocation.getArgument[ObligationState](0)))
          when(mockFinancialDataRepository.set(any())).thenReturn(Future.successful(testState))

          val result: Future[Result] = controller.setScenario(vpdId, SCENARIO_CENTRAL_ASSESSMENT_FROM_OBLIGATIONS)(fakeRequest)

          status(result) mustBe OK
          (contentAsJson(result) \ "vpdId").as[String] mustBe vpdId

          val obligationsCaptor: ArgumentCaptor[ObligationState] = ArgumentCaptor.forClass(classOf[ObligationState])
          verify(mockObligationsRepository).set(obligationsCaptor.capture())
          obligationsCaptor.getValue.vpdId mustBe vpdId
          capturedFinancialDataState().vpdId mustBe vpdId
        }
      }

      "must return BAD_REQUEST when scenario name is invalid" in {
        val result: Future[Result] = controller.setScenario(vpdId, INVALID_SCENARIO)(fakeRequest)

        status(result) mustBe BAD_REQUEST

        val jsonResponse = contentAsJson(result)
        (jsonResponse \ "error").as[String] mustBe "Invalid scenario"
        (jsonResponse \ "provided").as[String] mustBe INVALID_SCENARIO
      }
    }

    "clearForVpdId" - {
      "must return OK when financial data exists and is cleared successfully" in {
        when(mockFinancialDataRepository.get(eqTo(vpdId))).thenReturn(Future.successful(Some(testState)))
        when(mockFinancialDataRepository.set(any())).thenReturn(Future.successful(testState.copy(documentDetails = Seq.empty)))

        val result: Future[Result] = controller.clearForVpdId(vpdId)(fakeRequest)

        status(result) mustBe OK
        (contentAsJson(result) \ "vpdId").as[String] mustBe vpdId

        verify(mockFinancialDataRepository).get(eqTo(vpdId))
        verify(mockFinancialDataRepository).set(any())
      }

      "must return NOT_FOUND when no financial data exists for the VPD ID" in {
        when(mockFinancialDataRepository.get(eqTo(vpdId))).thenReturn(Future.successful(None))

        val result: Future[Result] = controller.clearForVpdId(vpdId)(fakeRequest)

        status(result) mustBe NOT_FOUND
        (contentAsJson(result) \ "vpdId").as[String] mustBe vpdId
      }
    }

    "clearAll" - {
      "must return OK when all data is cleared successfully" in {
        when(mockFinancialDataRepository.clear).thenReturn(Future.successful(Some(())))

        val result: Future[Result] = controller.clearAll()(fakeRequest)

        status(result) mustBe OK
        (contentAsJson(result) \ "message").as[String] must include("Successfully cleared all financial data")

        verify(mockFinancialDataRepository).clear
      }
    }

    "setCustom" - {
      "must return OK when valid FinancialDataState is provided" in {
        when(mockFinancialDataRepository.set(eqTo(testState))).thenReturn(Future.successful(testState))

        val result: Future[Result] = controller.setCustom(vpdId)(
          FakeRequest()
            .withHeaders("Content-Type" -> "application/json")
            .withBody(AnyContentAsJson(Json.toJson(testState)))
        )

        status(result) mustBe OK
        (contentAsJson(result) \ "vpdId").as[String] mustBe vpdId
        (contentAsJson(result) \ "documentCount").as[Int] mustBe testState.documentDetails.size

        verify(mockFinancialDataRepository).set(eqTo(testState))
      }

      "must return BAD_REQUEST when VPD ID in URL doesn't match body" in {
        val mismatchedState = testState.copy(vpdId = "XMVPD9999999999")

        val result: Future[Result] = controller.setCustom(vpdId)(
          FakeRequest()
            .withHeaders("Content-Type" -> "application/json")
            .withBody(AnyContentAsJson(Json.toJson(mismatchedState)))
        )

        status(result) mustBe BAD_REQUEST
        (contentAsJson(result) \ "error").as[String] mustBe "VPD ID mismatch"
      }

      "must return BAD_REQUEST when JSON is invalid" in {
        val result: Future[Result] = controller.setCustom(vpdId)(
          FakeRequest()
            .withHeaders("Content-Type" -> "application/json")
            .withBody(AnyContentAsJson(Json.obj("invalid" -> "data")))
        )

        status(result) mustBe BAD_REQUEST
        (contentAsJson(result) \ "error").as[String] mustBe "Invalid JSON"
      }

      "must return BAD_REQUEST when no JSON body is provided" in {
        val result: Future[Result] = controller.setCustom(vpdId)(fakeRequest)

        status(result) mustBe BAD_REQUEST
        (contentAsJson(result) \ "error").as[String] mustBe "Missing JSON body"
      }
    }
  }
}
