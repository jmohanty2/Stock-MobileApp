package com.joelwhissel.personalstocktracker.data.repository;

import android.content.SharedPreferences;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** Map-backed SharedPreferences; edits apply on commit() or apply(). */
final class InMemorySharedPreferences implements SharedPreferences {

    private final Map<String, Object> values = new HashMap<>();

    @Override
    public Map<String, ?> getAll() {
        return new HashMap<>(values);
    }

    @Override
    public String getString(String key, String defValue) {
        Object v = values.get(key);
        return v == null ? defValue : (String) v;
    }

    @Override
    @SuppressWarnings("unchecked")
    public Set<String> getStringSet(String key, Set<String> defValues) {
        Object v = values.get(key);
        return v == null ? defValues : new HashSet<>((Set<String>) v);
    }

    @Override
    public int getInt(String key, int defValue) {
        Object v = values.get(key);
        return v == null ? defValue : (Integer) v;
    }

    @Override
    public long getLong(String key, long defValue) {
        Object v = values.get(key);
        return v == null ? defValue : (Long) v;
    }

    @Override
    public float getFloat(String key, float defValue) {
        Object v = values.get(key);
        return v == null ? defValue : (Float) v;
    }

    @Override
    public boolean getBoolean(String key, boolean defValue) {
        Object v = values.get(key);
        return v == null ? defValue : (Boolean) v;
    }

    @Override
    public boolean contains(String key) {
        return values.containsKey(key);
    }

    @Override
    public Editor edit() {
        return new Editor() {
            private final Map<String, Object> pending = new HashMap<>();
            private final Set<String> removed = new HashSet<>();
            private boolean clear;

            private Editor put(String key, Object value) {
                pending.put(key, value);
                removed.remove(key);
                return this;
            }

            @Override
            public Editor putString(String key, String value) {
                return value == null ? remove(key) : put(key, value);
            }

            @Override
            public Editor putStringSet(String key, Set<String> values) {
                return values == null ? remove(key) : put(key, new HashSet<>(values));
            }

            @Override
            public Editor putInt(String key, int value) {
                return put(key, value);
            }

            @Override
            public Editor putLong(String key, long value) {
                return put(key, value);
            }

            @Override
            public Editor putFloat(String key, float value) {
                return put(key, value);
            }

            @Override
            public Editor putBoolean(String key, boolean value) {
                return put(key, value);
            }

            @Override
            public Editor remove(String key) {
                pending.remove(key);
                removed.add(key);
                return this;
            }

            @Override
            public Editor clear() {
                clear = true;
                return this;
            }

            @Override
            public boolean commit() {
                if (clear) values.clear();
                for (String key : removed) values.remove(key);
                values.putAll(pending);
                return true;
            }

            @Override
            public void apply() {
                commit();
            }
        };
    }

    @Override
    public void registerOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener l) {
    }

    @Override
    public void unregisterOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener l) {
    }
}
