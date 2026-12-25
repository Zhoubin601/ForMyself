// Exact audited-message revision subset, not general business SQL.
import { sha256Text } from '../src/shared/crypto/sha256Text.js'
import { messageQueries, messageWrites } from '../src/features/chat/storage/sqlite/kanataRepositorySql.js'
import { dependentQueries, dependentWrites, updateEffectValue } from '../src/features/chat/storage/sqlite/kanataMessageDependentsSql.js'
import { messageSnapshotQueries, messageSnapshotWrites, messageSnapshotDdl } from '../src/features/chat/storage/sqlite/kanataMessageSnapshot.js'
import { replyProofQueries } from '../src/features/chat/storage/sqlite/kanataReplyProvenance.js'
import { arrayOrderQueries } from '../src/features/chat/storage/sqlite/kanataArrayOrder.js'
import { eventAuditSupport, writeEventStatusAudit } from '../src/features/chat/storage/sqlite/kanataEventSnapshot.js'

const queries=[messageQueries.state,messageQueries.world,messageSnapshotQueries[0],replyProofQueries[0],
  arrayOrderQueries[0],eventAuditSupport,...['uncertain','events','replies','affectedEffects','baseline','remainingEffects'].map(key=>dependentQueries[key])]
const writes=[messageWrites.revise,messageWrites.redact,messageWrites.status,...messageSnapshotWrites,
  ...Object.values(dependentWrites),...Object.values(updateEffectValue),writeEventStatusAudit]
export const REVISION_STATEMENTS=Object.freeze(Object.fromEntries([
  ...queries.map(sql=>[sha256Text(sql),'query']),
  ...writes.map(sql=>[sha256Text(sql),'write']),
  ...messageSnapshotDdl.map(sql=>[sha256Text(sql),'ddl']),
].sort(([a],[b])=>a.localeCompare(b))))
