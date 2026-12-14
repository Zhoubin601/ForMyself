package com.yubin.formyself;

import android.content.Context;
import android.util.AtomicFile;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;
import java.security.SecureRandom;

import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public final class KanataP7FirstGenerationStageTest {
    @Test
    public void stagedDatabaseIsSealedAndDoesNotReplaceAuthority() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        File authoritative = KanataDurableTxControl.defaultControlRoot(context);
        boolean existed = Files.exists(authoritative.toPath(), LinkOption.NOFOLLOW_LINKS);
        byte[] kek = new byte[32];
        new SecureRandom().nextBytes(kek);
        KanataP7FirstGenerationStage.Staged staged = null;
        byte[] unwrapped = null;
        try {
            staged = KanataP7FirstGenerationStage.build(context, KanataKeyEnvelope.newHeader(), kek);
            assertEquals(context.getNoBackupFilesDir().getCanonicalFile(), staged.root.getCanonicalFile().getParentFile());
            assertNotEquals(authoritative.getCanonicalFile(), staged.root.getCanonicalFile());
            assertEquals(1L, staged.registration.totalBusinessRows);
            assertTrue(staged.registration.datasetIdentity.startsWith("p7-"));
            assertFalse(staged.registration.absent);
            KanataDurableTxControl.verifyGenerationMaterialsOnDisk(staged.root, staged.registration);
            File env = KanataDurableTxControl.generationEnvelopeFile(staged.root, staged.registration.generationId);
            unwrapped = KanataKeyEnvelope.unwrap(kek, KanataKeyEnvelope.readHeader(new AtomicFile(env)));
            assertEquals(32, unwrapped.length);
            assertEquals(existed, Files.exists(authoritative.toPath(), LinkOption.NOFOLLOW_LINKS));
        } finally {
            Arrays.fill(kek, (byte) 0);
            if (unwrapped != null) Arrays.fill(unwrapped, (byte) 0);
            if (staged != null) {
                Path root = staged.root.getCanonicalFile().toPath();
                Path base = context.getNoBackupFilesDir().getCanonicalFile().toPath();
                assertEquals(base, root.getParent());
                assertTrue(root.getFileName().toString().startsWith(".kanata-p7-stage-"));
                List<Path> children;
                try (java.util.stream.Stream<Path> paths = Files.walk(root)) {
                    children = paths.sorted(Comparator.reverseOrder()).collect(Collectors.toList());
                }
                for (Path child : children) Files.delete(child);
            }
        }
    }
}
