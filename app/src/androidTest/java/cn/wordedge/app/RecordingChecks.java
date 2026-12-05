package cn.wordedge.app;

import android.content.Context;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.zip.*;
import org.json.*;

final class RecordingChecks {
    static void run(Context context) throws Exception {
        RecordingStore store = RecordingStore.get(context);
        RecordingCatalog.Clip clip = store.catalog.clips("hello").stream()
                .filter(c -> c.accent() == RecordingOptions.Accent.US).findFirst().orElseThrow();
        if (!clip.valid()) throw new AssertionError("Bundled metadata invalid");
        byte[] original;
        try (InputStream in = context.getAssets().open(RecordingCatalog.BUNDLED + clip.id())) {
            original = in.readAllBytes();
        }
        File temporary = File.createTempFile("recording-check", ".ogg", context.getCacheDir());
        try {
            RecordingValidation.copy(new ByteArrayInputStream(original), temporary, clip);
            byte[] broken = original.clone(); broken[broken.length / 2] ^= 1;
            reject(() -> RecordingValidation.copy(new ByteArrayInputStream(broken), temporary, clip));
            reject(() -> RecordingValidation.copy(new ByteArrayInputStream(new byte[8]), temporary, clip));
            reject(() -> RecordingValidation.copy(new ByteArrayInputStream(new byte[original.length + 1]), temporary, clip));
            RecordingPacks.Choice choice = new RecordingPacks.Choice(ExamBook.values()[0], RecordingPacks.AccentGroup.US);
            RecordingPacks.Plan plan = RecordingPacks.plan(store, choice);
            RecordingCatalog.Clip member = plan.clips().values().iterator().next();
            JSONObject manifest = new JSONObject().put("format", 1).put("catalog", store.catalog.version)
                    .put("book", choice.book().id).put("accent", "US").put("ids", new JSONArray().put(member.id()));
            reject(() -> RecordingPacks.importPack(store, archive(manifest, "../outside", new byte[8])));
            reject(() -> RecordingPacks.importPack(store, archive(manifest, "audio/" + member.id(), new byte[8])));
            manifest.put("catalog", "incompatible");
            reject(() -> RecordingPacks.importPack(store, archive(manifest, "audio/" + member.id(), new byte[8])));
            try (InputStream in = context.getAssets().open(RecordingCatalog.BUNDLED + clip.id())) {
                RecordingValidation.copy(in, temporary, clip);
            }
            store.publish(clip, temporary);
            store.db().execSQL("INSERT OR REPLACE INTO packs VALUES('check/a',?,'paused')", new Object[]{store.catalog.version});
            store.db().execSQL("INSERT OR REPLACE INTO pack_items VALUES('check/a',?,'ready','')", new Object[]{clip.id()});
            store.deleteIfUnreferenced(clip.id());
            if (!new File(store.directory, clip.id()).exists()) throw new AssertionError("Shared file deleted");
            store.db().delete("pack_items", "pack_id='check/a'", null);
            store.db().delete("packs", "id='check/a'", null);
            RecordingCatalog.Clip shared=store.catalog.clips("retain").stream().filter(c->c.accent()==RecordingOptions.Accent.US).findFirst().orElseThrow();
            byte[] sharedBytes;
            try(InputStream in=context.getAssets().open(RecordingCatalog.BUNDLED+shared.id())){sharedBytes=in.readAllBytes();}
            RecordingPacks.Choice a=new RecordingPacks.Choice(ExamBook.CET4,RecordingPacks.AccentGroup.US);
            RecordingPacks.Choice b=new RecordingPacks.Choice(ExamBook.CET6,RecordingPacks.AccentGroup.US);
            for(RecordingPacks.Choice pack:java.util.List.of(a,b)) {
                JSONObject m=new JSONObject().put("format",1).put("catalog",store.catalog.version).put("book",pack.book().id).put("accent","US").put("ids",new JSONArray().put(shared.id()));
                RecordingPacks.importPack(store,archive(m,"audio/"+shared.id(),sharedBytes));
                if(!"paused".equals(RecordingPacks.state(store,pack)))throw new AssertionError("Partial pack falsely complete");
            }
            RecordingPacks.delete(store,a);
            if(!new File(store.directory,shared.id()).exists())throw new AssertionError("Other pack lost shared recording");
            RecordingPacks.delete(store,b);
        } finally { Files.deleteIfExists(temporary.toPath()); }
    }

    private static InputStream archive(JSONObject manifest, String name, byte[] bytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry("manifest.json"));
            zip.write(manifest.toString().getBytes(StandardCharsets.UTF_8)); zip.closeEntry();
            zip.putNextEntry(new ZipEntry("sources.tsv")); zip.write("sources".getBytes(StandardCharsets.UTF_8)); zip.closeEntry();
            zip.putNextEntry(new ZipEntry(name)); zip.write(bytes); zip.closeEntry();
        }
        return new ByteArrayInputStream(out.toByteArray());
    }

    private interface Checked { void run() throws Exception; }
    private static void reject(Checked action) throws Exception {
        try { action.run(); } catch (IOException expected) { return; }
        throw new AssertionError("Invalid recording accepted");
    }
}
