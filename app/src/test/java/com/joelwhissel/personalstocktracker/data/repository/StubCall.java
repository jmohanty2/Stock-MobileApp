package com.joelwhissel.personalstocktracker.data.repository;

import java.io.IOException;

import okhttp3.Request;
import okhttp3.ResponseBody;
import okio.Timeout;
import retrofit2.Call;
import retrofit2.Callback;
import retrofit2.Response;

/** A Retrofit call that returns a fixed response or throws a fixed exception. */
final class StubCall<T> implements Call<T> {

    private final Response<T> response;
    private final IOException failure;

    private StubCall(Response<T> response, IOException failure) {
        this.response = response;
        this.failure = failure;
    }

    static <T> StubCall<T> ok(T body) {
        return new StubCall<>(Response.success(body), null);
    }

    static <T> StubCall<T> httpError(int code) {
        return new StubCall<>(Response.error(code, ResponseBody.create("", null)), null);
    }

    static <T> StubCall<T> fail(IOException e) {
        return new StubCall<>(null, e);
    }

    @Override
    public Response<T> execute() throws IOException {
        if (failure != null) throw failure;
        return response;
    }

    @Override
    public void enqueue(Callback<T> callback) {
        throw new UnsupportedOperationException();
    }

    @Override
    public boolean isExecuted() {
        return false;
    }

    @Override
    public void cancel() {
    }

    @Override
    public boolean isCanceled() {
        return false;
    }

    @Override
    public Call<T> clone() {
        return new StubCall<>(response, failure);
    }

    @Override
    public Request request() {
        return new Request.Builder().url("http://localhost/").build();
    }

    @Override
    public Timeout timeout() {
        return Timeout.NONE;
    }
}
