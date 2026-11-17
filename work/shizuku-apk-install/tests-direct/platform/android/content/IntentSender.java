package android.content;
public final class IntentSender {
    public final IIntentSender target;
    public IntentSender(IIntentSender target){this.target=target;}
}
