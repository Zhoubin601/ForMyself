import { createHash } from 'node:crypto';
import { createReadStream, readFileSync, lstatSync } from 'node:fs';
import { join } from 'node:path';
import { pathToFileURL } from 'node:url';
import { supplementNames, validateCandidate } from './validate-candidate.mjs';

// This checks the retained bytes, not the origin, device, measurement or decision.
export async function verifyCandidateArtifacts(receipt, directory) {
  const shape = validateCandidate(receipt);
  const artifacts = [];
  if (shape.candidateReceiptComplete) {
    for (const name of supplementNames) {
      // Use fixed names, not paths taken from a receipt.
      const path = join(directory, name + '.evidence');
      try {
        const stat = lstatSync(path);
        if (!stat.isFile() || stat.size === 0) {
          artifacts.push({ name, state: 'not-nonempty-file' });
          continue;
        }
        const digest = createHash('sha256');
        let count = 0;
        for await (const chunk of createReadStream(path)) {
          count += chunk.length;
          if (count > stat.size) break;
          digest.update(chunk);
        }
        const same = count === stat.size &&
          digest.digest('hex') === receipt.supplements[name].artifactSha256;
        artifacts.push({ name, state: same ? 'sha256-match' : 'sha256-mismatch' });
      } catch {
        artifacts.push({ name, state: 'missing-or-unreadable' });
      }
    }
  }
  return {
    ...shape,
    artifactHashesMatch: artifacts.length === supplementNames.length &&
      artifacts.every(({ state }) => state === 'sha256-match'),
    artifacts,
  };
}

if (process.argv[1] && pathToFileURL(process.argv[1]).href === import.meta.url) {
  try {
    if (process.argv.length !== 3) throw new TypeError();
    const result = await verifyCandidateArtifacts(JSON.parse(readFileSync(0, 'utf8')), process.argv[2]);
    console.log(JSON.stringify(result));
    process.exitCode = result.artifactHashesMatch ? 0 : 1;
  } catch {
    console.error('Usage: node verify-candidate-artifacts.mjs <artifact-directory> < candidate.json');
    process.exitCode = 2;
  }
}
