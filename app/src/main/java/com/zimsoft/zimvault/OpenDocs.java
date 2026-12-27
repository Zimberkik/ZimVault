package com.zimsoft.zimvault;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;

import androidx.annotation.NonNull;
import androidx.activity.result.contract.ActivityResultContracts;

/**
 * Обычный выбор файлов, но с запросом права на запись — иначе оригинал не удалить.
 */
public class OpenDocs extends ActivityResultContracts.OpenMultipleDocuments {

    @NonNull
    @Override
    public Intent createIntent(@NonNull Context context, @NonNull String[] input) {
        Intent i = super.createIntent(context, input);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        return i;
    }
}
