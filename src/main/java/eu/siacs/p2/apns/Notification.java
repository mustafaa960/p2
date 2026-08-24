package eu.siacs.p2.apns;

public class Notification {

    public Aps aps = new Aps();

    /** Hash of account jid + device id. Lets the app pick the account this push belongs to. */
    public String account;

    /** Hash of muc jid + device id. Only set for pushes that belong to a channel. */
    public String channel;

    private Notification() {}

    public static Notification createContentAvailable(final String account, final String channel) {
        final Notification notification = new Notification();
        notification.aps.contentAvailable = 1;
        notification.account = account;
        notification.channel = channel;
        return notification;
    }

    public static Notification createAlert(final String account, final String channel) {
        final Notification notification = new Notification();
        notification.aps.alert = new Alert();
        notification.aps.alert.title = "New Message";
        notification.aps.alert.body = "You have a new message.";
        notification.aps.sound = "default";
        // wakes up the Notification Service Extension so the app can replace title and body with
        // the actual (decrypted) message before it is shown
        notification.aps.mutableContent = 1;
        notification.account = account;
        notification.channel = channel;
        return notification;
    }

    public static class Aps {
        public Alert alert;
        public Integer badge;
        public String sound;
        public Integer contentAvailable;
        public Integer mutableContent;
    }

    public static class Alert {
        public String title;
        public String subtitle;
        public String body;
    }
}
