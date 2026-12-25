package org.monitoring.catchholebackend;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.monitoring.catchholebackend.domain.analysis.repository.AnalysisJobRepository;
import org.monitoring.catchholebackend.domain.analysis.repository.AnalysisJobClaimRepository;
import org.monitoring.catchholebackend.domain.analysis.repository.AnalysisJobLeaseRecoveryRepository;
import org.monitoring.catchholebackend.domain.analysis.repository.AnalysisJobSourceRepository;
import org.monitoring.catchholebackend.domain.aitoken.repository.AiTokenAccountRepository;
import org.monitoring.catchholebackend.domain.aitoken.repository.AiTokenExtensionRequestRepository;
import org.monitoring.catchholebackend.domain.aitoken.repository.AiTokenGrantRepository;
import org.monitoring.catchholebackend.domain.aitoken.repository.AiTokenUsageRepository;
import org.monitoring.catchholebackend.domain.auth.repository.RefreshTokenRepository;
import org.monitoring.catchholebackend.domain.auth.service.AuthService;
import org.monitoring.catchholebackend.domain.character.repository.CharacterFactRepository;
import org.monitoring.catchholebackend.domain.character.repository.CharacterFactComparisonBatchRepository;
import org.monitoring.catchholebackend.domain.character.repository.CharacterSettingSchemaRepository;
import org.monitoring.catchholebackend.domain.character.repository.CharacterSnapshotSourceRepository;
import org.monitoring.catchholebackend.domain.character.repository.CharacterTimelineQueryRepository;
import org.monitoring.catchholebackend.domain.character.repository.SettingCandidateRepository;
import org.monitoring.catchholebackend.domain.character.repository.WorkCharacterRepository;
import org.monitoring.catchholebackend.domain.episode.repository.EpisodeRepository;
import org.monitoring.catchholebackend.domain.episode.repository.EpisodeAnalysisSummaryRepository;
import org.monitoring.catchholebackend.domain.episode.repository.EpisodePurgeDataRepository;
import org.monitoring.catchholebackend.domain.episode.repository.EpisodeSourcePurgeRequestRepository;
import org.monitoring.catchholebackend.domain.feedback.repository.FeedbackRepository;
import org.monitoring.catchholebackend.domain.legal.repository.LegalDocumentRepository;
import org.monitoring.catchholebackend.domain.member.repository.MemberRepository;
import org.monitoring.catchholebackend.domain.member.repository.MemberWithdrawalDataRepository;
import org.monitoring.catchholebackend.domain.member.repository.MemberWithdrawalRequestRepository;
import org.monitoring.catchholebackend.domain.paymentreview.repository.PaymentTopUpRepository;
import org.monitoring.catchholebackend.domain.relationship.repository.RelationshipCandidateRepository;
import org.monitoring.catchholebackend.domain.relationship.repository.RelationshipEvidenceRepository;
import org.monitoring.catchholebackend.domain.relationship.repository.RelationshipMentionGroupRepository;
import org.monitoring.catchholebackend.domain.relationship.repository.RelationshipRepository;
import org.monitoring.catchholebackend.domain.relationship.repository.RelationshipProcessingStateRepository;
import org.monitoring.catchholebackend.domain.upload.repository.UploadBatchRepository;
import org.monitoring.catchholebackend.domain.upload.repository.UploadFileRepository;
import org.monitoring.catchholebackend.domain.work.repository.WorkPurgeDataRepository;
import org.monitoring.catchholebackend.domain.work.repository.WorkPurgeRequestRepository;
import org.monitoring.catchholebackend.domain.work.repository.WorkRepository;
import org.monitoring.catchholebackend.domain.worldsetting.repository.WorldSettingCandidateRepository;
import org.monitoring.catchholebackend.domain.worldsetting.repository.WorldSettingComparisonBatchRepository;
import org.monitoring.catchholebackend.domain.worldsetting.repository.WorldSettingComparisonDecisionRepository;
import org.monitoring.catchholebackend.domain.worldsetting.repository.WorldSettingComparisonDecisionSourceRepository;
import org.monitoring.catchholebackend.domain.worldsetting.repository.WorldSettingRepository;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.jpa.mapping.JpaMetamodelMappingContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(properties = {
        "work.purge.scheduling-enabled=false",
        "member.withdrawal.scheduling-enabled=false",
        "episode.source-purge.scheduling-enabled=false",
        "service-usage.metrics.scheduling-enabled=false",
        "spring.autoconfigure.exclude="
                + "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration,"
                + "org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration"
})
@DisplayName("애플리케이션 Context 통합 테스트")
class CatchHoleBackendApplicationTests {

    @MockitoBean
    private org.monitoring.catchholebackend.domain.work.service.WorkCoverService workCoverService;

    @MockitoBean
    private org.monitoring.catchholebackend.domain.chat.service.ChatServiceImpl chatService;

    @MockitoBean
    private org.monitoring.catchholebackend.domain.chat.service.ChatSessionService chatSessionService;

    @MockitoBean
    private org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    @MockitoBean
    private org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate namedParameterJdbcTemplate;

    @MockitoBean
    private org.monitoring.catchholebackend.domain.relationship.repository.RelationshipGraphAnalysisRepository relationshipGraphAnalysisRepository;

    @MockitoBean
    private org.monitoring.catchholebackend.domain.relationship.repository.RelationshipHoldClosureRepository relationshipHoldClosureRepository;

    @MockitoBean
    private org.monitoring.catchholebackend.domain.analysis.repository.AnalysisReviewContinuationRepository analysisReviewContinuationRepository;

    @MockitoBean
    private org.monitoring.catchholebackend.domain.relationship.repository.RelationshipBackfillWorkRepository relationshipBackfillWorkRepository;

    @MockitoBean
    private org.monitoring.catchholebackend.domain.relationship.service.RelationshipBackfillService relationshipBackfillCoordinator;

    @MockitoBean
    private org.monitoring.catchholebackend.domain.relationship.repository.RelationshipGraphNodeRepository relationshipGraphNodeRepository;

    @MockitoBean
    private org.monitoring.catchholebackend.domain.relationship.repository.RelationshipGraphEdgeRepository relationshipGraphEdgeRepository;

    @MockitoBean
    private org.monitoring.catchholebackend.domain.relationship.repository.RelationshipGraphEventRepository relationshipGraphEventRepository;


    @MockitoBean
    private AuthService authService;

    @MockitoBean
    private MemberRepository memberRepository;

    @MockitoBean
    private MemberWithdrawalRequestRepository memberWithdrawalRequestRepository;

    @MockitoBean
    private MemberWithdrawalDataRepository memberWithdrawalDataRepository;

    @MockitoBean
    private RefreshTokenRepository refreshTokenRepository;

    @MockitoBean
    private LegalDocumentRepository legalDocumentRepository;

    @MockitoBean
    private WorkRepository workRepository;

    @MockitoBean
    private EpisodeRepository episodeRepository;

    @MockitoBean
    private EpisodeAnalysisSummaryRepository episodeAnalysisSummaryRepository;

    @MockitoBean
    private org.monitoring.catchholebackend.domain.validation.repository.ValidationReportRepository validationReportRepository;

    @MockitoBean
    private org.monitoring.catchholebackend.domain.validation.repository.ValidationRequestKeyRepository validationRequestKeyRepository;

    @MockitoBean
    private org.monitoring.catchholebackend.domain.validation.repository.ValidationBaselineSourceRepository validationBaselineSourceRepository;

    @MockitoBean
    private org.monitoring.catchholebackend.domain.validation.repository.ValidationJobRepository validationJobRepository;

    @MockitoBean
    private org.monitoring.catchholebackend.domain.validation.repository.ValidationCorrectionRepository validationCorrectionRepository;

    @MockitoBean
    private org.monitoring.catchholebackend.domain.validation.repository.ValidationJudgmentRepository validationJudgmentRepository;

    @MockitoBean
    private org.monitoring.catchholebackend.domain.validation.repository.ValidationJudgmentHistoryRepository validationJudgmentHistoryRepository;

    @MockitoBean
    private org.monitoring.catchholebackend.domain.validation.repository.ValidationReviewCompletionRepository validationReviewCompletionRepository;

    @MockitoBean
    private org.monitoring.catchholebackend.domain.validation.repository.ValidationSettingsApplicationRepository validationSettingsApplicationRepository;

    @MockitoBean
    private org.monitoring.catchholebackend.domain.episode.repository.EpisodeUploadPolicyRepository episodeUploadPolicyRepository;

    @MockitoBean
    private EpisodePurgeDataRepository episodePurgeDataRepository;

    @MockitoBean
    private EpisodeSourcePurgeRequestRepository episodeSourcePurgeRequestRepository;

    @MockitoBean
    private UploadBatchRepository uploadBatchRepository;

    @MockitoBean
    private UploadFileRepository uploadFileRepository;

    @MockitoBean
    private org.monitoring.catchholebackend.domain.upload.repository.SettingBookRevisionRepository settingBookRevisionRepository;

    @MockitoBean
    private WorkPurgeRequestRepository workPurgeRequestRepository;

    @MockitoBean
    private WorkPurgeDataRepository workPurgeDataRepository;

    @MockitoBean
    private TransactionTemplate transactionTemplate;

    @MockitoBean
    private PlatformTransactionManager platformTransactionManager;

    @MockitoBean
    private AnalysisJobRepository analysisJobRepository;

    @MockitoBean
    private AnalysisJobSourceRepository analysisJobSourceRepository;

    @MockitoBean
    private org.monitoring.catchholebackend.domain.analysis.repository.CandidateReviewMetadataRepository candidateReviewMetadataRepository;

    @MockitoBean
    private AnalysisJobClaimRepository analysisJobClaimRepository;

    @MockitoBean
    private AnalysisJobLeaseRecoveryRepository analysisJobLeaseRecoveryRepository;

    @MockitoBean
    private org.monitoring.catchholebackend.domain.analysis.repository.AnalysisMetricsSnapshotRepository analysisMetricsSnapshotRepository;

    @MockitoBean
    private org.monitoring.catchholebackend.domain.analysis.repository.AnalysisLatestCompletedRequestRepository analysisLatestCompletedRequestRepository;

    @MockitoBean
    private org.monitoring.catchholebackend.global.monitoring.ServiceUsageSnapshotRepository serviceUsageSnapshotRepository;

    @MockitoBean
    private org.monitoring.catchholebackend.domain.analysis.service.AnalysisResultReadyTracker analysisResultReadyTracker;

    @MockitoBean
    private AiTokenAccountRepository aiTokenAccountRepository;

    @MockitoBean
    private AiTokenExtensionRequestRepository aiTokenExtensionRequestRepository;

    @MockitoBean
    private AiTokenGrantRepository aiTokenGrantRepository;

    @MockitoBean
    private AiTokenUsageRepository aiTokenUsageRepository;

    @MockitoBean
    private PaymentTopUpRepository paymentTopUpRepository;

    @MockitoBean
    private org.monitoring.catchholebackend.domain.paymentreview.repository.PaidTermsRepository paidTermsRepository;

    @MockitoBean
    private org.monitoring.catchholebackend.domain.paymentreview.repository.PurchaseConsentRepository purchaseConsentRepository;

    @MockitoBean
    private org.monitoring.catchholebackend.domain.paymentreview.repository.PaymentRefundRepository paymentRefundRepository;

    @MockitoBean
    private FeedbackRepository feedbackRepository;

    @MockitoBean
    private SettingCandidateRepository settingCandidateRepository;

    @MockitoBean
    private WorkCharacterRepository workCharacterRepository;

    @MockitoBean
    private CharacterFactRepository characterFactRepository;

    @MockitoBean
    private CharacterFactComparisonBatchRepository characterFactComparisonBatchRepository;

    @MockitoBean
    private CharacterSettingSchemaRepository characterSettingSchemaRepository;

    @MockitoBean
    private CharacterSnapshotSourceRepository characterSnapshotSourceRepository;

    @MockitoBean
    private RelationshipRepository relationshipRepository;

    @MockitoBean
    private RelationshipCandidateRepository relationshipCandidateRepository;

    @MockitoBean
    private RelationshipEvidenceRepository relationshipEvidenceRepository;

    @MockitoBean
    private RelationshipMentionGroupRepository relationshipMentionGroupRepository;

    @MockitoBean
    private RelationshipProcessingStateRepository relationshipProcessingStateRepository;

    @MockitoBean
    private org.monitoring.catchholebackend.domain.worldimage.repository.WorldImageThemeAssetRepository worldImageThemeAssetRepository;

    @MockitoBean
    private org.monitoring.catchholebackend.domain.worldimage.repository.WorldImageCatalogRepository worldImageCatalogRepository;

    @MockitoBean
    private org.monitoring.catchholebackend.domain.worldimage.repository.WorldSettingImageRepository worldSettingImageRepository;

    @MockitoBean
    private org.monitoring.catchholebackend.domain.worldimage.repository.CharacterImageRepository characterImageRepository;

    @MockitoBean
    private org.monitoring.catchholebackend.domain.worldimage.repository.PrivateImageVaultRepository privateImageVaultRepository;

    @MockitoBean
    private org.monitoring.catchholebackend.domain.worldimage.repository.PrivateWorldImageRepository privateWorldImageRepository;

    @MockitoBean
    private WorldSettingRepository worldSettingRepository;

    @MockitoBean
    private WorldSettingCandidateRepository worldSettingCandidateRepository;

    @MockitoBean
    private WorldSettingComparisonBatchRepository worldSettingComparisonBatchRepository;

    @MockitoBean
    private WorldSettingComparisonDecisionRepository worldSettingComparisonDecisionRepository;

    @MockitoBean
    private WorldSettingComparisonDecisionSourceRepository worldSettingComparisonDecisionSourceRepository;

    @MockitoBean
    private CharacterTimelineQueryRepository characterTimelineQueryRepository;

    @MockitoBean
    private org.monitoring.catchholebackend.domain.settingtool.repository.SettingToolChunkRepository settingToolChunkRepository;

    @MockitoBean
    private jakarta.persistence.EntityManager entityManager;

    @MockitoBean
    private JpaMetamodelMappingContext jpaMetamodelMappingContext;

    @MockitoBean
    private org.monitoring.catchholebackend.domain.worldimage.service.WorldImageBackfillService worldImageBackfillService;

    @Test
    @DisplayName("Spring ApplicationContext를 로드한다")
    void contextLoads() {
    }

}
