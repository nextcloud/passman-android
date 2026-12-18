/*
 * Passman Android App
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */
package es.wolfi.app.passman.offline;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.graphics.Rect;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.View;

import androidx.recyclerview.widget.RecyclerView;
import androidx.test.annotation.UiThreadTest;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.ArrayList;
import java.util.List;

import es.wolfi.app.passman.R;
import es.wolfi.app.passman.adapters.CustomFieldEditAdapter;
import es.wolfi.app.passman.adapters.CustomFieldViewAdapter;
import es.wolfi.passman.API.Credential;
import es.wolfi.passman.API.CustomField;

@RunWith(AndroidJUnit4.class)
public class CustomFieldLayoutTest {
    @Test
    @UiThreadTest
    public void detailsScrollToLastPasswordField() {
        assertLastFieldReachable(R.layout.fragment_credential_display,
                new CustomFieldViewAdapter(passwordFields(12), null));
    }

    @Test
    @UiThreadTest
    public void editScrollsToLastPasswordField() {
        assertLastFieldReachable(R.layout.fragment_credential_edit,
                new CustomFieldEditAdapter(passwordFields(12)));
    }

    @Test
    @UiThreadTest
    public void addScrollsToLastPasswordField() {
        assertLastFieldReachable(R.layout.fragment_credential_add,
                new CustomFieldEditAdapter(passwordFields(20)));
    }

    private static Credential passwordFields(int count) {
        List<CustomField> fields = new ArrayList<>();
        for (int i = 1; i <= count; i++) {
            CustomField field = new CustomField();
            field.setLabel("Password field " + i);
            field.setFieldType("password");
            field.setSecret(true);
            field.setValue("dummy");
            fields.add(field);
        }
        return new Credential() {
            @Override
            public List<CustomField> getCustomFieldsList() {
                return fields;
            }
        };
    }

    private static void assertLastFieldReachable(int layout, RecyclerView.Adapter<?> adapter) {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Context themed = new ContextThemeWrapper(context, context.getApplicationInfo().theme);
        View screen = LayoutInflater.from(themed).inflate(layout, null);
        RecyclerView fields = screen.findViewById(R.id.customFieldsList);
        fields.setAdapter(adapter);

        // Give the form a phone-sized viewport, shorter than the list of fields.
        float density = context.getResources().getDisplayMetrics().density;
        int width = Math.round(360 * density);
        int height = Math.round(800 * density);
        screen.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        screen.layout(0, 0, width, height);

        assertEquals(adapter.getItemCount(), fields.getChildCount());
        View last = fields.getLayoutManager().findViewByPosition(adapter.getItemCount() - 1);
        assertNotNull(last);

        Rect bounds = new Rect(0, 0, last.getWidth(), last.getHeight());
        last.requestRectangleOnScreen(bounds, true);
        assertTrue(last.getLocalVisibleRect(bounds));
        assertEquals(last.getHeight(), bounds.height());
    }
}
