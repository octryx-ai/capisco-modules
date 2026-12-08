package ai.octryx.capisco.modules.integration.mail;

import ai.octryx.capisco.blob.BlobService;
import ai.octryx.capisco.blob.BlobSettings;
import ai.octryx.capisco.blob.DownloadTokens;
import ai.octryx.capisco.blob.StoredBlobRepository;
import ai.octryx.capisco.blob.storage.BlobContentRepository;
import ai.octryx.capisco.blob.storage.DatabaseBlobStorage;
import ai.octryx.capisco.connector.ConnectorHttp;
import ai.octryx.capisco.connector.ConnectorRegistry;
import ai.octryx.capisco.conversation.access.ConversationViewer;
import ai.octryx.capisco.conversation.access.ConversationViewers;
import ai.octryx.capisco.conversation.repository.ConversationEntryRepository;
import ai.octryx.capisco.conversation.repository.ConversationRepository;
import ai.octryx.capisco.conversation.service.*;
import ai.octryx.capisco.environment.EnvironmentVariableService;
import ai.octryx.capisco.messaging.MessageChannels;
import ai.octryx.capisco.messaging.PlatformMessagingHost;
import ai.octryx.capisco.messaging.inbound.InboundAccountRepository;
import ai.octryx.capisco.messaging.inbound.InboundAdapters;
import ai.octryx.capisco.messaging.records.ModuleRecordStore;
import ai.octryx.capisco.messaging.sections.ModuleAdminSections;
import ai.octryx.capisco.moduleapi.messaging.TriggerGateway;
import ai.octryx.capisco.outbox.*;
import ai.octryx.capisco.util.SecretEncryption;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManagerFactory;
import org.jasypt.encryption.StringEncryptor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;

/**
 * The core's real conversation, attachment, outbox, inbound and record services on an in-memory database, with the
 * module providers found by the core's own discovery. Secrets use a reversible test cipher; triggers are recorded.
 */
@Configuration
@EnableTransactionManagement(proxyTargetClass = true)
@EnableJpaRepositories(basePackageClasses = {ConversationRepository.class, OutboxMessageRepository.class,
        InboundAccountRepository.class, ModuleRecordStore.class, StoredBlobRepository.class, BlobContentRepository.class})
@Import({ConversationStore.class, ConversationWriter.class, ConversationMerges.class, ModuleConversations.class,
        ModuleConversationSends.class, ModuleConversationFiles.class, EntryDeliveryStatus.class, OutboxService.class,
        OutboxWorker.class, ModuleRecordStore.class, PlatformMessagingHost.class})
public class MailCoreConfig {

    /** Trigger runs as the core would start them: once per idempotency key. */
    public static final class RecordedTriggers implements TriggerGateway {
        public final Map<String, Map<String, Object>> fired = Collections.synchronizedMap(new LinkedHashMap<>());

        final Map<Long, java.util.function.Supplier<List<Map<String, Object>>>> hooks = new HashMap<>();

        @Override
        public List<Map<String, Object>> runWorkspaceHook(String type, long workspace, Map<String, Object> input,
                                                           Duration timeout) {
            return hooks.containsKey(workspace) ? hooks.get(workspace).get() : List.of();
        }

        @Override
        public int fire(String triggerType, long accountId, Map<String, Object> payload, String idempotencyKey) {
            if (fired.containsKey(idempotencyKey)) return 0;
            fired.put(idempotencyKey, payload);
            return 1;
        }
    }

    @Bean DataSource dataSource() {
        return new DriverManagerDataSource("jdbc:h2:mem:mail-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
    }

    @Bean LocalContainerEntityManagerFactoryBean entityManagerFactory(DataSource ds) {
        var f = new LocalContainerEntityManagerFactoryBean();
        f.setDataSource(ds);
        f.setPackagesToScan("ai.octryx.capisco.conversation.model", "ai.octryx.capisco.outbox",
                "ai.octryx.capisco.messaging.inbound", "ai.octryx.capisco.messaging.records", "ai.octryx.capisco.blob");
        f.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
        f.setJpaPropertyMap(Map.of("hibernate.hbm2ddl.auto", "create-drop"));
        return f;
    }

    @Bean PlatformTransactionManager transactionManager(EntityManagerFactory f) { return new JpaTransactionManager(f); }

    @Bean ObjectMapper objectMapper() { return new ObjectMapper(); }

    @Bean RecordedTriggers triggers() { return new RecordedTriggers(); }

    /** Record fields for {@code {{record.<field>}}}: the ticket T-9 of any workspace has the priority High. */
    @Bean ai.octryx.capisco.conversation.snippet.RecordValues recordValues() {
        return (workspaceId, type, key) -> "ticket".equals(type) && "T-9".equals(key)
                ? java.util.Map.of("priority", "High", "due_at", "2026-12-09") : java.util.Map.of();
    }

    @Bean MessageChannels messageChannels(org.springframework.beans.factory.ObjectProvider<ai.octryx.capisco.moduleapi.messaging.MessagingHost> host) {
        return new MessageChannels(host);
    }

    @Bean InboundAdapters inboundAdapters(org.springframework.beans.factory.ObjectProvider<ai.octryx.capisco.moduleapi.messaging.MessagingHost> host) {
        return new InboundAdapters(host);
    }

    @Bean ModuleAdminSections moduleAdminSections(org.springframework.beans.factory.ObjectProvider<ai.octryx.capisco.moduleapi.messaging.MessagingHost> host) {
        return new ModuleAdminSections(host);
    }

    @Bean OutboxSettings outboxSettings() { return new OutboxSettings(3, 1, 60, 60, 20); }

    @Bean ConversationReferences conversationReferences() { return new ConversationReferences("C"); }

    @Bean EnvironmentVariableService environmentVariables() {
        return new EnvironmentVariableService(null) {
            @Override
            public String resolve(String text) {
                return text == null ? null : text.replace("${MAIL_PASSWORD}", "s3cret");
            }
        };
    }

    @Bean SecretEncryption secretEncryption() {
        return new SecretEncryption(new StringEncryptor() {
            @Override public String encrypt(String message) {
                return "enc:" + Base64.getEncoder().encodeToString(message.getBytes(StandardCharsets.UTF_8));
            }

            @Override public String decrypt(String encrypted) {
                return new String(Base64.getDecoder().decode(encrypted.substring(4)), StandardCharsets.UTF_8);
            }
        });
    }

    /** The test flag of the egress policy lets loopback through; everything else follows the default rules. */
    @Bean ConnectorRegistry connectorRegistry() {
        return new ConnectorRegistry(List.of(), List.of(), List.of(), true,
                new ConnectorHttp(Duration.ofSeconds(1), Duration.ofSeconds(2), 1 << 20), (a, id, d) -> { });
    }

    @Bean BlobSettings blobSettings() { return new BlobSettings("database", "", 26_214_400, 300, false, ""); }

    @Bean BlobService blobService(StoredBlobRepository blobs, BlobContentRepository contents, BlobSettings settings,
                                  ConversationEntryRepository entries, ConversationRepository conversations,
                                  ConversationStore store) {
        ConversationViewers viewers = new ConversationViewers(null, null, null, null, "EXTERNAL") {
            @Override public ConversationViewer current(Long pageId) { throw new IllegalStateException("no session"); }
        };
        return new BlobService(blobs, new DatabaseBlobStorage(contents), settings, new DownloadTokens("test-key", null),
                List.of(new ConversationEntryBlobs(entries, conversations, store, viewers)));
    }
}
