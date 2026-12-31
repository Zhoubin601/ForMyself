package com.yubin.formyself;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ContentResolver;
import android.content.Intent;
import android.net.Uri;
import android.provider.DocumentsContract;

import androidx.activity.result.ActivityResult;

import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.ActivityCallback;
import com.getcapacitor.annotation.CapacitorPlugin;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

@CapacitorPlugin(name = "BackupFile")
public class BackupFilePlugin extends Plugin {
    @PluginMethod
    public void save(PluginCall call) {
        String filename = call.getString("filename", "");
        String cachePath = call.getString("cachePath", "");
        if (!filename.matches("ForMyself_Full_Backup_[0-9]{4}-[0-9]{2}-[0-9]{2}\\.json")
            || !cachePath.matches("backup-exports/[0-9a-f-]{36}\\.enc")
            || !new File(getContext().getCacheDir(), cachePath).isFile()) {
            call.reject("INVALID_BACKUP_FILE");
            return;
        }

        Intent picker = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        picker.addCategory(Intent.CATEGORY_OPENABLE);
        picker.setType("application/json");
        picker.putExtra(Intent.EXTRA_TITLE, filename);
        try {
            startActivityForResult(call, picker, "finishSave");
        } catch (ActivityNotFoundException exception) {
            call.reject("BACKUP_FILE_PICKER_UNAVAILABLE");
        }
    }

    @ActivityCallback
    private void finishSave(PluginCall call, ActivityResult result) {
        if (call == null) return;
        File source = new File(getContext().getCacheDir(), call.getString("cachePath"));
        if (result.getResultCode() == Activity.RESULT_CANCELED) {
            source.delete();
            call.resolve(new JSObject().put("saved", false));
            return;
        }
        Intent selection = result.getData();
        Uri destination = selection == null ? null : selection.getData();
        if (result.getResultCode() != Activity.RESULT_OK || destination == null) {
            source.delete();
            call.reject("BACKUP_FILE_DESTINATION_MISSING");
            return;
        }
        getBridge().execute(() -> writeBackup(call, source, destination));
    }

    private void writeBackup(PluginCall call, File source, Uri destination) {
        ContentResolver resolver = getContext().getContentResolver();
        try (InputStream input = new FileInputStream(source);
             OutputStream stream = resolver.openOutputStream(destination, "wt")) {
            if (stream == null) throw new IOException("Backup output stream unavailable");
            byte[] buffer = new byte[16384];
            int bytesRead;
            while ((bytesRead = input.read(buffer)) != -1) {
                stream.write(buffer, 0, bytesRead);
            }
        } catch (IOException | SecurityException exception) {
            try {
                DocumentsContract.deleteDocument(resolver, destination);
            } catch (IOException | RuntimeException ignored) {
                // Some document providers cannot remove a partially written document.
            }
            call.reject("BACKUP_FILE_WRITE_FAILED");
            return;
        } finally {
            source.delete();
        }
        call.resolve(new JSObject().put("saved", true));
    }
}
