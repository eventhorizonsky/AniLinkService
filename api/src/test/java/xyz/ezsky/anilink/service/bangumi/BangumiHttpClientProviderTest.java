package xyz.ezsky.anilink.service.bangumi;

import org.junit.jupiter.api.Test;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

class BangumiHttpClientProviderTest {

    @Test
    void preferIpv4KeepsAllAddressesAndPutsV4First() throws Exception {
        InetAddress v6 = InetAddress.getByAddress(new byte[]{0x24, 0x00, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1});
        InetAddress v4a = InetAddress.getByAddress(new byte[]{104, 18, 10, (byte) 118});
        InetAddress v4b = InetAddress.getByAddress(new byte[]{104, 18, 11, (byte) 118});
        List<InetAddress> sorted = BangumiHttpClientProvider.preferIpv4(List.of(v6, v4a, v4b));
        assertEquals(3, sorted.size());
        assertInstanceOf(Inet4Address.class, sorted.get(0));
        assertInstanceOf(Inet4Address.class, sorted.get(1));
        assertEquals(v4a, sorted.get(0));
        assertEquals(v4b, sorted.get(1));
        assertInstanceOf(Inet6Address.class, sorted.get(2));
        assertEquals(v6, sorted.get(2));
    }
}
