-- 策略修订号只在规则保存时递增，旧审阅允许重新评估一次。
USE aiops;

SET @stmt = IF(EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='team_approval_ai_policy' AND column_name='policy_revision'),
  'SELECT 1', 'ALTER TABLE team_approval_ai_policy ADD COLUMN policy_revision BIGINT NOT NULL DEFAULT 1');
PREPARE policy_alter FROM @stmt; EXECUTE policy_alter; DEALLOCATE PREPARE policy_alter;

SET @stmt = IF(EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='team_approval_ai_review' AND column_name='policy_revision'),
  'SELECT 1', 'ALTER TABLE team_approval_ai_review ADD COLUMN policy_revision BIGINT NULL');
PREPARE policy_alter FROM @stmt; EXECUTE policy_alter; DEALLOCATE PREPARE policy_alter;
