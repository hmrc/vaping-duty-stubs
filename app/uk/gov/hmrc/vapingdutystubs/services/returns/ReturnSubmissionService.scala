/*
 * Copyright 2025 HM Revenue & Customs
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

package uk.gov.hmrc.vapingdutystubs.services.returns

import play.api.Logging
import uk.gov.hmrc.vapingdutystubs.data.financialdata.FinancialDataStubData
import uk.gov.hmrc.vapingdutystubs.models.financialdata.FinancialDataState
import uk.gov.hmrc.vapingdutystubs.models.returns.ReturnSubmission
import uk.gov.hmrc.vapingdutystubs.models.returns.submit.ReturnCreateRequest
import uk.gov.hmrc.vapingdutystubs.repositories.{FinancialDataRepository, ObligationsRepository, ReturnSubmissionRepository}
import uk.gov.hmrc.vapingdutystubs.utils.{ChargeReferenceGenerator, RandomUUIDGenerator}

import java.time.{Clock, Instant}
import javax.inject.{Inject, Singleton}
import scala.concurrent.{ExecutionContext, Future}

@Singleton
class ReturnSubmissionService @Inject()(
                                         returnSubmissionRepository: ReturnSubmissionRepository,
                                         obligationsRepository: ObligationsRepository,
                                         financialDataRepository: FinancialDataRepository,
                                         chargeReferenceGenerator: ChargeReferenceGenerator,
                                         uuidGenerator: RandomUUIDGenerator,
                                         clock: Clock
                                       )(implicit ec: ExecutionContext) extends Logging {

  /**
   * Processes a return submission request.
   *
   * @param vpdId         The VPD ID from the request header
   * @param returnRequest The validated return create request
   * @return Future[Either[String, ReturnSubmission]] - Left for validation errors, Right for successful submission
   */
  def processSubmission(vpdId: String, returnRequest: ReturnCreateRequest): Future[Either[String, ReturnSubmission]] = {
    logger.info(s"[ReturnSubmissionService] Processing submission for vpdId: $vpdId, periodKey: ${returnRequest.periodKey}")
    logger.debug(s"[ReturnSubmissionService] Validating return request for vpdId: $vpdId, periodKey: ${returnRequest.periodKey}")
    // Validate the request
    returnRequest.validate match {
      case Left(validationError) =>
        logger.warn(s"[ReturnSubmissionService] Business validation failed for vpdId: $vpdId, periodKey: ${returnRequest.periodKey}, error: $validationError")
        Future.successful(Left(validationError))

      case Right(_) =>
        logger.info(s"[ReturnSubmissionService] Validation passed for vpdId: $vpdId, periodKey: ${returnRequest.periodKey}")

        val now = Instant.now(clock)
        val submissionId = uuidGenerator.uuid
        val chargeReference = chargeReferenceGenerator.generate(returnRequest.totalDutyDue.totalDue)

        if (chargeReference.isDefined) {
          logger.debug(s"[ReturnSubmissionService] Generated submissionId: $submissionId, chargeReference: ${chargeReference.get}")
        } else {
          logger.debug(s"[ReturnSubmissionService] Generated submissionId: $submissionId, no chargeReference (totalDue is zero)")
        }

        val submission: ReturnSubmission = buildSubmission(vpdId, returnRequest, now, submissionId, chargeReference)

        logger.info(s"[ReturnSubmissionService] Saving submission to repository for vpdId: $vpdId, periodKey: ${returnRequest.periodKey}")

        for {
          _ <- returnSubmissionRepository.set(submission)
          _ = logger.info(s"[ReturnSubmissionService] Successfully saved submission for vpdId: $vpdId, periodKey: ${returnRequest.periodKey}, chargeRef: $chargeReference")
          _ = logger.info(s"[ReturnSubmissionService] Marking obligation as fulfilled for vpdId: $vpdId, periodKey: ${returnRequest.periodKey}")
          obligationResult <- obligationsRepository.markAsFulfilled(vpdId, returnRequest.periodKey, now)
          _ = logger.info(s"[ReturnSubmissionService] Obligation marked as fulfilled: ${obligationResult.isDefined} for vpdId: $vpdId, periodKey: ${returnRequest.periodKey}")
          _ <- generateFinancialData(submission)
        } yield {
          logger.info(s"[ReturnSubmissionService] Successfully completed submission for vpdId: $vpdId, periodKey: ${returnRequest.periodKey}, submissionId: $submissionId")
          Right(submission)
        }
    }
  }

  private def buildSubmission(vpdId: String,
                              returnRequest: ReturnCreateRequest,
                              now: Instant,
                              submissionId: String,
                              chargeReference: Option[String]) = {

    // This is required to simulate the API response, submitting an empty array will return a None when retrieving the data.
    def emtpyReturnsToNone = {
      returnRequest.vapingProductsProduced.copy(
        returns = if (returnRequest.vapingProductsProduced.returns.contains(Seq.empty)) {
          None
        } else {
          returnRequest.vapingProductsProduced.returns
        }
      )
    }

    val submission = ReturnSubmission(
      vpdId = vpdId,
      periodKey = returnRequest.periodKey,
      chargeReference = chargeReference,
      submittedReturn = returnRequest.copy(
        vapingProductsProduced = emtpyReturnsToNone
      ),
      submittedAt = now,
      submissionId = submissionId
    )
    submission
  }

  /**
   * Updates the stored financial data for a return submission. Any outstanding central assessment
   * for the submitted period is removed (the return replaces it), then a normal return charge is
   * added if a charge reference exists. Nil returns add no charge.
   *
   * @param submission The return submission
   * @return Future[Unit]
   */
  private def generateFinancialData(submission: ReturnSubmission): Future[Unit] = {
    val isReplacedCentralAssessment = FinancialDataStubData.isOutstandingCentralAssessmentFor(submission.periodKey)
    val newDocuments = submission.chargeReference
      .map(_ => FinancialDataStubData.fromReturnSubmission(submission).documentDetails)
      .getOrElse(Seq.empty)

    financialDataRepository.get(submission.vpdId).flatMap { existingStateOpt =>
      val existingDocuments = existingStateOpt.map(_.documentDetails).getOrElse(Seq.empty)
      val (replacedCentralAssessments, remainingDocuments) = existingDocuments.partition(isReplacedCentralAssessment)

      if (replacedCentralAssessments.isEmpty && newDocuments.isEmpty) {
        logger.info(s"[ReturnSubmissionService] Skipping financial data generation (nil return) for vpdId: ${submission.vpdId}, periodKey: ${submission.periodKey}")
        Future.successful(())
      } else {
        if (replacedCentralAssessments.nonEmpty) {
          logger.info(s"[ReturnSubmissionService] Replacing ${replacedCentralAssessments.size} outstanding central assessment(s) for vpdId: ${submission.vpdId}, periodKey: ${submission.periodKey}")
        }

        val now = Instant.now(clock)
        val updatedState = existingStateOpt match {
          case Some(existingState) =>
            logger.info(s"[ReturnSubmissionService] Updating existing financial data for vpdId: ${submission.vpdId} (${existingState.documentDetails.size} existing documents)")
            existingState.copy(
              noDataIdentified = false,
              documentDetails = remainingDocuments ++ newDocuments,
              lastUpdated = now
            )
          case None =>
            logger.info(s"[ReturnSubmissionService] Creating new financial data for vpdId: ${submission.vpdId}")
            FinancialDataState(
              vpdId = submission.vpdId,
              noDataIdentified = false,
              documentDetails = newDocuments,
              lastUpdated = now
            )
        }

        financialDataRepository.set(updatedState).map { _ =>
          logger.info(s"[ReturnSubmissionService] Successfully updated financial data for vpdId: ${submission.vpdId}, periodKey: ${submission.periodKey}")
        }
      }
    }
  }
}
