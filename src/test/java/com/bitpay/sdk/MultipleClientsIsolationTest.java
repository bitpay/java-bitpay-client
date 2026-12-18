/*
 * Copyright (c) 2019 BitPay
 */

package com.bitpay.sdk;

import com.bitpay.sdk.client.BitPayClient;
import com.bitpay.sdk.client.ResourceClient;
import com.bitpay.sdk.util.GuidGenerator;
import com.bitpay.sdk.util.KeyUtils;
import com.bitpay.sdk.util.TokenContainer;
import java.io.File;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.function.Function;
import org.bitcoinj.crypto.ECKey;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

/**
 * Two Client objects in the same JVM must never share credentials or endpoints.
 */
public class MultipleClientsIsolationTest {

    @TempDir
    Path tempDir;

    @AfterEach
    public void resetKeyUtilsSelection() throws Exception {
        // KeyUtils keeps the selected file in static fields. Reset them so other tests are not affected.
        for (String name : Arrays.asList("privateKey", "PrivateKeyFile")) {
            Field field = KeyUtils.class.getDeclaredField(name);
            field.setAccessible(true);
            field.set(null, null);
        }
    }

    @Test
    public void each_client_should_use_its_own_bitpay_client_and_tokens_for_every_resource() throws Exception {
        Client clientA = createClient("tokenA");
        Client clientB = createClient("tokenB");

        List<Function<Client, ResourceClient>> resources = Arrays.asList(
            Client::getInvoiceClient,
            Client::getRefundClient,
            Client::getBillClient,
            Client::getLedgerClient,
            Client::getPayoutRecipientsClient,
            Client::getPayoutClient,
            Client::getPayoutGroupClient,
            Client::getSettlementClient,
            Client::getWalletClient,
            Client::getRateClient,
            client -> {
                try {
                    return com.bitpay.sdk.client.CurrencyClient.getInstance(
                        (BitPayClient) readField(client, "bitPayClient")
                    );
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            }
        );

        for (Function<Client, ResourceClient> resource : resources) {
            ResourceClient resourceA = resource.apply(clientA);
            ResourceClient resourceB = resource.apply(clientB);

            Assertions.assertNotSame(resourceA, resourceB, resourceA.getClass().getSimpleName());
            Assertions.assertSame(readField(clientA, "bitPayClient"), readField(resourceA, "bitPayClient"));
            Assertions.assertSame(readField(clientB, "bitPayClient"), readField(resourceB, "bitPayClient"));

            if (hasField(resourceA, "accessTokens")) {
                Assertions.assertSame(readField(clientA, "tokenContainer"), readField(resourceA, "accessTokens"));
                Assertions.assertSame(readField(clientB, "tokenContainer"), readField(resourceB, "accessTokens"));
            }
        }
    }

    @Test
    public void second_client_should_send_requests_with_its_own_connection_and_token() throws Exception {
        BitPayClient connectionA = Mockito.mock(BitPayClient.class);
        BitPayClient connectionB = Mockito.mock(BitPayClient.class);
        TokenContainer tokensA = tokens("tokenA");
        TokenContainer tokensB = tokens("tokenB");
        Client clientA = new Client(connectionA, "identityA", tokensA, Mockito.mock(GuidGenerator.class));
        Client clientB = new Client(connectionB, "identityB", tokensB, Mockito.mock(GuidGenerator.class));

        callIgnoringErrors(() -> clientA.getInvoice("invoiceA"));
        Mockito.clearInvocations(connectionA, connectionB);

        callIgnoringErrors(() -> clientB.getInvoice("invoiceB"));
        callIgnoringErrors(() -> clientB.getPayout("payoutB"));

        Assertions.assertTrue(Mockito.mockingDetails(connectionB).getInvocations().size() >= 2);
        Mockito.verifyNoInteractions(connectionA);
        Assertions.assertTrue(
            Mockito.mockingDetails(connectionB).getInvocations().toString().contains("tokenB")
        );
    }

    @Test
    public void private_key_file_should_not_be_replaced_by_a_key_selected_before_with_an_uri() throws Exception {
        ECKey keyA = KeyUtils.createEcKey();
        ECKey keyB = KeyUtils.createEcKey();
        File fileA = this.tempDir.resolve("keyA.key").toFile();
        File fileB = this.tempDir.resolve("keyB.key").toFile();
        Files.write(fileA.toPath(), keyA.toASN1());
        Files.write(fileB.toPath(), keyB.toASN1());

        // Another part of the application selects key B through the URI overload.
        KeyUtils.loadEcKey(fileB.toURI());

        Client client = createClient("tokenA");
        ECKey loaded = client.getEcKey(new PrivateKey(fileA.getAbsolutePath()));

        Assertions.assertEquals(keyA.getPrivateKeyAsHex(), loaded.getPrivateKeyAsHex());
    }

    private Client createClient(String token) {
        return new Client(
            Mockito.mock(BitPayClient.class),
            "identity-" + token,
            tokens(token),
            Mockito.mock(GuidGenerator.class)
        );
    }

    private TokenContainer tokens(String token) {
        TokenContainer tokenContainer = new TokenContainer();
        tokenContainer.addMerchant(token);
        tokenContainer.addPayout(token);
        return tokenContainer;
    }

    private interface ThrowingCall {
        void run() throws Exception;
    }

    private void callIgnoringErrors(ThrowingCall call) {
        try {
            call.run();
        } catch (Exception ignored) {
            // The mocked connection returns no response. Only the request matters here.
        }
    }

    private static boolean hasField(Object target, String name) {
        try {
            target.getClass().getDeclaredField(name);
            return true;
        } catch (NoSuchFieldException e) {
            return false;
        }
    }

    private static Object readField(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }
}
