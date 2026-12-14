package io.github.kgelinas.jalfnotifier.ui;
import io.github.kgelinas.jalfnotifier.R;
import io.github.kgelinas.jalfnotifier.ui.*;
import io.github.kgelinas.jalfnotifier.data.*;
import io.github.kgelinas.jalfnotifier.data.repository.*;
import io.github.kgelinas.jalfnotifier.worker.*;
import io.github.kgelinas.jalfnotifier.util.*;


import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.TypedValue;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuInflater;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.AutoCompleteTextView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.fragment.app.Fragment;
import androidx.core.widget.TextViewCompat;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;

import com.bumptech.glide.Glide;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.imageview.ShapeableImageView;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

public class ConversationFragment extends Fragment {

    private static final String TAG = "ConversationFragment";

    private static final String ARG_CONVO_LINK = "conversationLink";
    private static final String ARG_OTHER_ID = "otherUserId";
    private static final String ARG_OTHER_NAME = "otherName";
    private static final String ARG_AVATAR_URL = "avatarUrl";
    private static final String ARG_SEX_ICON_URL = "sexIconUrl";
    private static final String ARG_IS_ONLINE = "isOnline";

    private final OkHttpClient client = JalfNotifierApplication.httpClient();
    private boolean isLoadingMore = false;
    private okhttp3.OkHttpClient aiClient;
    private volatile okhttp3.Call activeAiCall;
    private android.os.PowerManager.WakeLock aiWakeLock;

    // Caching for LLM Retries/Fallbacks
    private JSONObject lastMyProfile;
    private JSONObject lastOtherProfile;
    private String lastHistory;
    private String lastSpecificMessage;
    private int currentLlmIndex = 0;
    private String[] pendingAiOptions = null;
    private String pendingAiError = null;
    private boolean pendingAiErrorHasNext = false;

    private enum AiTone {
        DEFAULT,
        FORMAL,
        SHORTEN,
        LONGER,
        CUSTOM
    }
    private AiTone selectedAiTone = AiTone.DEFAULT;
    private String customAiToneText = "";
    private String lastDraftToRefine = null;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private String conversationLink;
    private String otherName;
    private String otherUserId;
    private String myUserId;
    private String fullCookie;
    private String suid;

    private SwipeRefreshLayout swipeRefresh;
    private RecyclerView recyclerMessages;
    private TextInputEditText editMessage;
    private MaterialButton btnSend;
    private MaterialButton btnGeminiGenerate;
    private final List<String> accumulatedAiSuggestions = new ArrayList<>();
    private BottomSheetDialog assistantDialog;
    private View assistantSheetView;
    private MessageAdapter.MessageItem targetedReplyItem = null;
    private boolean isAiGenerating = false;
    private String currentGeneratingStatus = null;
    private volatile String currentStreamingPreview = "";
    private MaterialButton btnQueueMessage;
    private TextView txtTypingIndicator;
    private View imgOnlineIndicator;

    private MessageAdapter messageAdapter;
    private final List<MessageAdapter.MessageItem> messageList = new ArrayList<>();
    private MessageAdapter.MessageItem aiLoadingItem;

    private boolean isLoading = false;
    private int totalMessagesCount = 0;
    private int visibleMessagesCount = 0;
    private String oldestMessageTimestamp = null;
    private boolean isEphemeral = false;

    public static ConversationFragment newInstance(String convoLink, String otherId, String name, String avatar,
            String sexIcon, boolean isOnline) {
        ConversationFragment fragment = new ConversationFragment();
        Bundle args = new Bundle();
        args.putString(ARG_CONVO_LINK, convoLink);
        args.putString(ARG_OTHER_ID, otherId);
        args.putString(ARG_OTHER_NAME, name);
        args.putString(ARG_AVATAR_URL, avatar);
        args.putString(ARG_SEX_ICON_URL, sexIcon);
        args.putBoolean(ARG_IS_ONLINE, isOnline);
        fragment.setArguments(args);
        return fragment;
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (getArguments() != null) {
            conversationLink = getArguments().getString(ARG_CONVO_LINK);
            otherUserId = getArguments().getString(ARG_OTHER_ID);
            otherName = getArguments().getString(ARG_OTHER_NAME);
        }
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
            @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.layout_fragment_conversation, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        setupNavigationPill(view);

        String avatarUrl = getArguments() != null ? getArguments().getString(ARG_AVATAR_URL) : null;
        String sexIconUrl = getArguments() != null ? getArguments().getString(ARG_SEX_ICON_URL) : null;

        Context context = requireContext();
        AppPrefs prefs = AppPrefs.getInstance(context);
        myUserId = prefs.getString(ApiConstants.KEY_USER_ID, "");
        SecurePrefs secure = SecurePrefs.get(context);
        fullCookie = secure.getString(ApiConstants.KEY_FULL_COOKIE, "");
        suid = secure.getString(ApiConstants.KEY_SUID, "");

        setupToolbar(view, otherName, avatarUrl, sexIconUrl);

        swipeRefresh = view.findViewById(R.id.swipe_refresh_conversation);
        recyclerMessages = view.findViewById(R.id.recycler_messages);
        editMessage = view.findViewById(R.id.edit_message);
        btnSend = view.findViewById(R.id.btn_send);
        btnGeminiGenerate = view.findViewById(R.id.btn_gemini_generate);
        btnQueueMessage = view.findViewById(R.id.btn_queue_message);
        txtTypingIndicator = view.findViewById(R.id.txt_typing_indicator);

        btnGeminiGenerate.setOnClickListener(v -> {
            if (isAiGenerating) {
                showAssistantBottomSheet();
                return;
            }
            targetedReplyItem = null;
            showAssistantBottomSheet();
        });
        btnQueueMessage.setOnClickListener(v -> queueAutoMessage());

        editMessage.addTextChangedListener(new android.text.TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                updateButtonStates();
                if (s != null && s.length() > 0) {
                    sendTypingIndicator();
                }
            }

            @Override
            public void afterTextChanged(android.text.Editable s) {
            }
        });
        updateButtonStates();
        updateAiButtonVisibility();

        LinearLayoutManager layoutManager = new LinearLayoutManager(context);
        layoutManager.setStackFromEnd(true);
        recyclerMessages.setLayoutManager(layoutManager);

        messageAdapter = new MessageAdapter(messageList, myUserId);
        messageAdapter.setOnMessageClickListener(new MessageAdapter.OnMessageClickListener() {
            @Override
            public void onPendingMessageClick(MessageAdapter.MessageItem item) {
                if (item.isPending) {
                    restorePendingMessage(item);
                }
            }

            @Override
            public void onMessageLongClick(MessageAdapter.MessageItem item) {
                // No longer used for AI, but keeping interface for stability
            }
        });
        recyclerMessages.setAdapter(messageAdapter);

        // Swipe-to-AI-Reply
        ItemTouchHelper itemTouchHelper = new ItemTouchHelper(new SwipeToReplyCallback(context(), position -> {
            if (position != RecyclerView.NO_POSITION && position < messageList.size()) {
                MessageAdapter.MessageItem item = messageList.get(position);
                targetedReplyItem = item;
                showAssistantBottomSheet();
                // Reset the swiped view state
                mainHandler.postDelayed(() -> messageAdapter.notifyItemChanged(position), 100);
            }
        }));
        itemTouchHelper.attachToRecyclerView(recyclerMessages);

        int colorPrimary = com.google.android.material.color.MaterialColors.getColor(requireContext(), com.google.android.material.R.attr.colorPrimary, android.graphics.Color.BLUE);
        int colorSurface = com.google.android.material.color.MaterialColors.getColor(requireContext(), com.google.android.material.R.attr.colorSurface, android.graphics.Color.WHITE);
        swipeRefresh.setColorSchemeColors(colorPrimary);
        swipeRefresh.setProgressBackgroundColorSchemeColor(colorSurface);

        swipeRefresh.setOnRefreshListener(() -> {
            if (!isLoading && visibleMessagesCount < totalMessagesCount && oldestMessageTimestamp != null) {
                fetchMessages(oldestMessageTimestamp);
            } else {
                swipeRefresh.setRefreshing(false);
            }
        });

        recyclerMessages.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView recyclerView, int dx, int dy) {
                super.onScrolled(recyclerView, dx, dy);
                if (dy < 0) {
                    int firstVisibleItem = layoutManager.findFirstVisibleItemPosition();
                    if (firstVisibleItem <= 10 && !isLoading && visibleMessagesCount < totalMessagesCount
                            && oldestMessageTimestamp != null) {
                        fetchMessages(oldestMessageTimestamp);
                    }
                }
            }
        });

        btnSend.setOnClickListener(v -> sendMessage());
        editMessage.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEND) {
                sendMessage();
                return true;
            }
            if (event != null && event.getKeyCode() == android.view.KeyEvent.KEYCODE_ENTER
                    && event.getAction() == android.view.KeyEvent.ACTION_DOWN) {
                if (!event.isShiftPressed()) {
                    sendMessage();
                    return true;
                }
            }
            return false;
        });

        MaterialButton btnEphemeralToggle = view.findViewById(R.id.btn_ephemeral_toggle);
        LinearLayout bottomBar = view.findViewById(R.id.bottom_bar_container);
        btnEphemeralToggle.setOnClickListener(v -> {
            isEphemeral = !isEphemeral;
            updateEphemeralUI(btnEphemeralToggle, bottomBar);
        });
        updateEphemeralUI(btnEphemeralToggle, bottomBar);

        MaterialButton btnAttachPhoto = view.findViewById(R.id.btn_attach_photo);
        btnAttachPhoto.setOnClickListener(v -> showPhotoPicker());

        MaterialButton btnFlirtPicker = view.findViewById(R.id.btn_flirt_picker);
        if (btnFlirtPicker != null) {
            btnFlirtPicker.setOnClickListener(v -> showFlirtPicker());
        }

        if (conversationLink == null || conversationLink.isEmpty()) {
            if (getActivity() instanceof MainActivity) {
                conversationLink = ((MainActivity) getActivity()).findConversationForUser(otherUserId);
            }
        }

        if (conversationLink != null && !conversationLink.isEmpty()) {
            fetchMessages(null);
        } else if (otherUserId != null && !otherUserId.isEmpty()) {
            searchConversationLinkAndFetch(otherUserId, 0);
        }

        requireActivity().addMenuProvider(new androidx.core.view.MenuProvider() {
            @Override
            public void onCreateMenu(@NonNull Menu menu, @NonNull MenuInflater menuInflater) {
                if (getActivity() instanceof ConversationActivity) {
                    menuInflater.inflate(R.menu.menu_conversation, menu);
                } else {
                    menu.clear();
                }
            }

            @Override
            public boolean onMenuItemSelected(@NonNull MenuItem menuItem) {
                return handleMenuItemSelected(menuItem);
            }
        }, getViewLifecycleOwner(), androidx.lifecycle.Lifecycle.State.RESUMED);
    }

    // Migrated to MenuProvider
    // Migrated logic to MenuProvider
    public boolean handleMenuItemSelected(@NonNull MenuItem item) {
        int id = item.getItemId();
        if (id == R.id.action_archive) {
            archiveConversation();
            return true;
        } else if (id == R.id.action_delete) {
            deleteConversation();
            return true;
        }
        return false;
    }

    private final Runnable clearTypingRunnable = () -> {
        View v = getView();
        if (v == null)
            return;
        TextView title = v.findViewById(R.id.toolbar_conv_title);
        if (title != null && otherName != null) {
            title.setText(otherName);
        }
        if (txtTypingIndicator != null) {
            txtTypingIndicator.setVisibility(View.GONE);
        }
    };

    private void showTypingIndicator() {
        View v = getView();
        if (v == null)
            return;
        TextView title = v.findViewById(R.id.toolbar_conv_title);
        if (title != null && otherName != null) {
            title.setText(otherName + getString(R.string.typing_indicator_suffix));

        }
        if (txtTypingIndicator != null && otherName != null) {
            txtTypingIndicator.setText(getString(R.string.typing_indicator_full, otherName));

            txtTypingIndicator.setVisibility(View.VISIBLE);
        }
        mainHandler.removeCallbacks(clearTypingRunnable);
        mainHandler.postDelayed(clearTypingRunnable, 3000);
    }

    private void updateReadReceipts(String readUntil) {
        boolean changed = false;
        for (MessageAdapter.MessageItem msg : messageList) {
            if (msg.fromUserLink != null && msg.fromUserLink.contains(myUserId) && !msg.isRead) {
                if (msg.postedIso8601 != null && msg.postedIso8601.compareTo(readUntil) <= 0) {
                    msg.isRead = true;
                    changed = true;
                }
            }
        }
        if (changed) {
            messageAdapter.notifyDataSetChanged();
        }
    }

    private static final long LIVE_POLL_INTERVAL_MS = 8_000L;
    private final Runnable liveRefreshRunnable = new Runnable() {
        @Override
        public void run() {
            if (!isFragmentSafe() || !isResumed()) {
                return;
            }
            if (!isLoading && conversationLink != null && !conversationLink.isEmpty()) {
                fetchMessages(null, true);
            }
            mainHandler.postDelayed(this, LIVE_POLL_INTERVAL_MS);
        }
    };

    private final BroadcastReceiver sseReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if ("io.github.kgelinas.jalfnotifier.SSE_EVENT".equals(intent.getAction())) {
                String type = intent.getStringExtra("type");
                String data = intent.getStringExtra("data");
                if (data == null || type == null)
                    return;

                try {
                    JSONObject d = new JSONObject(data);
                    String link = d.optString("conversation_link", "");
                    if (link.isEmpty() && d.has("message")) {
                        JSONObject msg = d.optJSONObject("message");
                        if (msg != null) {
                            link = msg.optString("conversation_link", "");
                        }
                    }
                    if (link.isEmpty() && d.has("conversation")) {
                        JSONObject convo = d.optJSONObject("conversation");
                        if (convo != null) {
                            link = convo.optString("conversation_link", "");
                        }
                    }
                    String sourceUserId = "";
                    if (d.has("source")) {
                        JSONObject source = d.optJSONObject("source");
                        if (source != null) {
                            String uLink = source.optString("user_link", "");
                            sourceUserId = StringUtils.extractUserIdFromLink(uLink);
                            if (link.isEmpty() && otherUserId != null && uLink.contains(otherUserId)) {
                                link = conversationLink;
                            }
                        }
                    }
                    boolean isFromSelf = myUserId != null && !myUserId.isEmpty() && myUserId.equals(sourceUserId);
                    AppLogger.log(TAG, "SSE Received event: " + type + ", data contains link: " + link);

                    // convo_all_unread_messages_count_changed carries no conversation_link,
                    // so it must be handled outside the isSameConversation guard.
                    if ("convo_all_unread_messages_count_changed".equals(type)) {
                        fetchMessages(null, true);
                        sendReadReceipt();
                    } else if (link != null && isSameConversation(link, conversationLink)) {
                        AppLogger.log(TAG, "SSE event matched current conversation: " + type);
                        if ("convo_typing".equals(type)) {
                            if (!isFromSelf) {
                                showTypingIndicator();
                            }
                        } else if ("convo_read_until".equals(type)) {
                            String readUntil = d.optString("read_until", "");
                            if (!readUntil.isEmpty()) {
                                updateReadReceipts(readUntil);
                            }
                        } else if (type.startsWith("convo_") || "message".equals(type)) {
                            fetchMessages(null, true);
                            sendReadReceipt();
                        }
                    }
                } catch (Exception e) {
                    AppLogger.log(TAG, "Error in sseReceiver onReceive processing", e);
                }
            }
        }
    };

    @Override
    public void onResume() {
        super.onResume();
        if (conversationLink != null && getContext() != null) {
            JalfNotificationTask.cancelTypingNotification(requireContext(), conversationLink);
        }
        if (messageAdapter != null && getContext() != null) {
            AppPrefs prefs = AppPrefs.getInstance(getContext());
            boolean blurNsfw = prefs.getBoolean(ApiConstants.KEY_BLUR_NSFW, true);
            // messageAdapter doesn't have setBlurNsfw yet, I should add it or just notifyDataSetChanged since it reads prefs in onBind
            messageAdapter.notifyDataSetChanged();
        }
        if (pendingAiOptions != null) {
            onAiOptionsReceived(pendingAiOptions);
            pendingAiOptions = null;
        } else if (pendingAiError != null) {
            showAssistantError(pendingAiError, pendingAiErrorHasNext);
            pendingAiError = null;
        } else if (isAiGenerating || (activeAiCall != null && !activeAiCall.isCanceled())) {
            setAiGeneratingState(true, currentGeneratingStatus);
        }
        updateAiButtonVisibility();
        IntentFilter filter = new IntentFilter("io.github.kgelinas.jalfnotifier.SSE_EVENT");
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            requireContext().registerReceiver(sseReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            requireContext().registerReceiver(sseReceiver, filter);
        }
        sendReadReceipt();
        if (!messageList.isEmpty() && !isLoading && conversationLink != null && !conversationLink.isEmpty()) {
            fetchMessages(null, true);
        }
        mainHandler.removeCallbacks(liveRefreshRunnable);
        mainHandler.postDelayed(liveRefreshRunnable, LIVE_POLL_INTERVAL_MS);
    }

    @Override
    public void onPause() {
        super.onPause();
        requireContext().unregisterReceiver(sseReceiver);
        mainHandler.removeCallbacks(clearTypingRunnable);
        mainHandler.removeCallbacks(liveRefreshRunnable);
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        // Do not cancel activeAiCall so in-flight generation can complete and be saved in background
        updateKeepScreenOnFlag(false);
        if (assistantDialog != null) {
            try {
                if (assistantDialog.isShowing()) {
                    assistantDialog.dismiss();
                }
            } catch (Exception ignored) {}
            assistantDialog = null;
            assistantSheetView = null;
        }
        if (activeAiCall == null || activeAiCall.isCanceled()) {
            setAiGeneratingState(false, null);
        }
    }

    private void setupToolbar(View view, String name, String avatar, String sexIcon) {
        MaterialToolbar toolbar = view.findViewById(R.id.toolbar_conversation);
        if (getActivity() instanceof ConversationActivity) {
            AppCompatActivity activity = (AppCompatActivity) getActivity();
            activity.setSupportActionBar(toolbar);
            if (activity.getSupportActionBar() != null) {
                activity.getSupportActionBar().setDisplayHomeAsUpEnabled(true);
                activity.getSupportActionBar().setDisplayShowTitleEnabled(false);
            }
        } else {
            // In tablet mode/MainActivity, we use the toolbar directly to avoid leaking
            // into the activity bar
            toolbar.inflateMenu(R.menu.menu_conversation);
            toolbar.setOnMenuItemClickListener(item -> handleMenuItemSelected(item));
        }

        // Navigation listener: if in an activity that isn't MainActivity, finish.
        // If in MainActivity, maybe we don't need it or it clears the detail pane.
        toolbar.setNavigationOnClickListener(v -> {
            if (getActivity() instanceof ConversationActivity) {
                getActivity().finish();
            } else {
                // In dual pane, maybe hide detail or just do nothing
            }
        });

        TextView title = view.findViewById(R.id.toolbar_conv_title);
        ShapeableImageView imgAvatar = view.findViewById(R.id.toolbar_conv_avatar);
        ImageView imgSex = view.findViewById(R.id.toolbar_conv_sex_icon);
        View sexContainer = view.findViewById(R.id.toolbar_conv_sex_icon_container);

        if (name != null)
            title.setText(name);

        imgOnlineIndicator = view.findViewById(R.id.toolbar_conv_online_indicator);
        boolean initialOnline = getArguments() != null && getArguments().getBoolean(ARG_IS_ONLINE, false);
        if (!initialOnline && otherUserId != null && !otherUserId.isEmpty()) {
            JSONObject otherCached = ProfileCacheManager.getInstance().getProfile(otherUserId);
            if (otherCached != null) {
                String onlineVal = otherCached.optString("online", "0");
                initialOnline = "1".equals(onlineVal) || otherCached.optBoolean("online", false)
                        || otherCached.optBoolean("is_online", false);
            }
        }
        if (imgOnlineIndicator != null) {
            imgOnlineIndicator.setVisibility(initialOnline ? View.VISIBLE : View.GONE);
        }

        if (avatar != null && !avatar.isEmpty()) {
            Glide.with(this).load(avatar).circleCrop()
                    .placeholder(R.drawable.ic_default_avatar)
                    .error(R.drawable.ic_default_avatar).into(imgAvatar);
        }
        if (sexIcon != null && !sexIcon.isEmpty()) {
            sexContainer.setVisibility(View.VISIBLE);
            Glide.with(this).load(sexIcon).into(imgSex);
        } else {
            sexContainer.setVisibility(View.GONE);
        }

        View infoContainer = title.getParent() instanceof View ? (View) title.getParent() : title;
        infoContainer.setOnClickListener(v -> {
            if (otherUserId != null && !otherUserId.isEmpty()) {
                Intent intent = new Intent(context(), ProfileActivity.class);
                intent.putExtra("userId", otherUserId);
                intent.putExtra("name", name);
                intent.putExtra("avatarUrl", avatar);
                intent.putExtra("fromChat", true);
                startActivity(intent);
            }
        });
    }

    private boolean isFragmentSafe() {
        return isAdded() && getContext() != null;
    }

    private Context context() {
        Context c = getContext();
        return c != null ? c : getActivity();
    }

    private void fetchMessages(String beforeTimestamp) {
        fetchMessages(beforeTimestamp, false);
    }

    private void fetchMessages(String beforeTimestamp, boolean silent) {
        if (conversationLink == null || conversationLink.isEmpty())
            return;
        if (silent && isLoading)
            return;
        isLoading = true;
        if (beforeTimestamp == null && !silent)
            swipeRefresh.setRefreshing(true);

        String url = getAbsoluteUrl(conversationLink);
        if (url.contains("?")) {
            url += "&count=80";
        } else {
            url += "?count=80";
        }
        if (beforeTimestamp != null && !beforeTimestamp.isEmpty()) {
            try {
                url += "&before=" + java.net.URLEncoder.encode(beforeTimestamp, "UTF-8");
            } catch (Exception e) {
                AppLogger.log(TAG, "Error encoding timestamp in fetchMessages", e);
            }
        }

        Request request = new Request.Builder()
                .url(url)
                .addHeader("Cookie", fullCookie)
                .addHeader("x-csrftoken", suid)
                .addHeader("User-Agent", ApiConstants.USER_AGENT)
                .addHeader("Accept", "application/vnd.jalf.convo.conversation+json; charset=utf-8")
                .build();

        client.newCall(request).enqueue(new Callback() {
            @Override
            public void onFailure(@NonNull Call call, @NonNull IOException e) {
                mainHandler.post(() -> {
                    if (!isFragmentSafe()) return;
                    isLoading = false;
                    if (!silent) {
                        swipeRefresh.setRefreshing(false);
                        Toast.makeText(context(), R.string.error_network, Toast.LENGTH_SHORT).show();
                    }

                });
            }

            @Override
            public void onResponse(@NonNull Call call, @NonNull Response response) throws IOException {
                mainHandler.post(() -> {
                    if (!isFragmentSafe()) return;
                    isLoading = false;
                    if (!silent) {
                        swipeRefresh.setRefreshing(false);
                    }
                });
                try (Response r = response) {
                    if (r.isSuccessful() && r.body() != null) {
                        String finalPath = r.request().url().encodedPath();
                        if (finalPath != null && !finalPath.isEmpty() && !finalPath.equals(conversationLink) && finalPath.contains("/conversations/")) {
                            conversationLink = finalPath;
                            if (otherUserId != null && !otherUserId.isEmpty() && getContext() != null) {
                                getContext().getSharedPreferences("ConversationLinks", Context.MODE_PRIVATE)
                                        .edit().putString(otherUserId, conversationLink).apply();
                            }
                        }

                        String body = NetworkUtils.responseToString(r);
                        JSONObject root = new JSONObject(body);

                        if (root.has("messages_count") && beforeTimestamp == null) {
                            totalMessagesCount = root.getInt("messages_count");
                        }

                        if (root.has("can_post") && !"yes".equals(root.getString("can_post"))) {
                            String canPost = root.getString("can_post");
                            mainHandler.post(() -> {
                                if (!isFragmentSafe() || getView() == null)
                                    return;
                                editMessage.setEnabled(false);
                                btnSend.setEnabled(false);
                                if ("blocked_by_user".equals(canPost)) {
                                    editMessage.setHint(R.string.error_blocked_by_user);

                                } else if ("other_temporarily_suspended".equals(canPost)) {
                                    editMessage.setHint(getString(R.string.convo_other_suspended));
                                } else {
                                    editMessage.setHint(R.string.error_cannot_reply);

                                }
                            });
                        }

                        JSONArray msgs = root.optJSONArray("messages");
                        if (msgs == null)
                            msgs = new JSONArray();

                        String otherReadUntil = "";
                        boolean parsedOnline = false;
                        JSONArray otherMembers = root.optJSONArray("other_members");
                        if (otherMembers != null && otherMembers.length() > 0) {
                            JSONObject om = otherMembers.getJSONObject(0);
                            if (!om.isNull("read_until")) {
                                otherReadUntil = om.optString("read_until", "");
                            }
                            String onlineVal = om.optString("online", "0");
                            parsedOnline = "1".equals(onlineVal) || om.optBoolean("online", false)
                                    || om.optBoolean("is_online", false);
                        }

                        final boolean isOnlineResult = parsedOnline;
                        mainHandler.post(() -> {
                            if (isFragmentSafe() && imgOnlineIndicator != null) {
                                imgOnlineIndicator.setVisibility(isOnlineResult ? View.VISIBLE : View.GONE);
                            }
                        });

                        List<MessageAdapter.MessageItem> newItems = new ArrayList<>();
                        for (int i = 0; i < msgs.length(); i++) {
                            JSONObject m = msgs.getJSONObject(i);
                            MessageAdapter.MessageItem item = new MessageAdapter.MessageItem();
                            item.fromUserLink = m.optString("from_user_link");
                            item.messageLink = m.optString("message_link");
                            item.postedIso8601 = m.optString("posted");
                            JSONObject content = m.optJSONObject("content");
                            if (content != null) {
                                item.text = content.optString("text");
                                if ((item.text == null || item.text.isEmpty()) && content.has("text_template")) {
                                    String tpl = content.optString("text_template", "");
                                    boolean isMine = item.fromUserLink != null && item.fromUserLink.endsWith("/" + myUserId);
                                    String senderName = isMine ? getMyDisplayName() : (otherName != null ? otherName : "");
                                    item.text = tpl.replace("%%USERNAME%%", senderName);
                                }
                                item.photoUrl = content.optString("fullsize_uri",
                                        content.optString("thumbnail_uri", content.optString("image_uri", "")));
                                item.nsfwRank = StringUtils.extractRankFromLink(content.optString("photo_rating_link", ""));

                                if (item.text == null || item.text.isEmpty()) {
                                    if (content.has("profile")) {
                                        JSONObject prof = content.optJSONObject("profile");
                                        String profName = prof != null ? prof.optString("username", "") : "";
                                        item.text = "👤 " + (profName.isEmpty() ? "Profil partagé" : profName);
                                        if (prof != null && prof.has("thumbnail_uriref")) {
                                            item.photoUrl = prof.optString("thumbnail_uriref", "");
                                        }
                                    } else if (content.has("story")) {
                                        JSONObject story = content.optJSONObject("story");
                                        String storyTitle = story != null ? story.optString("story_title", "") : "";
                                        item.text = "📖 " + (storyTitle.isEmpty() ? "Histoire partagée" : storyTitle);
                                    } else if (content.has("video")) {
                                        JSONObject video = content.optJSONObject("video");
                                        String vidTitle = video != null ? video.optString("title", "") : "";
                                        item.text = "🎬 " + (vidTitle.isEmpty() ? "Vidéo partagée" : vidTitle);
                                        if (video != null && video.has("thumbnail_uri")) {
                                            item.photoUrl = video.optString("thumbnail_uri", "");
                                        }
                                    } else if (content.has("photo")) {
                                        JSONObject photo = content.optJSONObject("photo");
                                        item.text = "📷 Photo partagée";
                                        if (photo != null && photo.has("thumbnail_uri")) {
                                            item.photoUrl = photo.optString("thumbnail_uri", "");
                                        }
                                    }
                                }
                            }
                            item.isEphemeral = m.optJSONObject("ephemeral") != null;

                            if (item.fromUserLink != null && item.fromUserLink.endsWith("/" + myUserId)) {
                                if (!otherReadUntil.isEmpty() && item.postedIso8601 != null) {
                                    item.isRead = item.postedIso8601.compareTo(otherReadUntil) <= 0;
                                }
                            }

                            if ((item.text != null && !item.text.isEmpty())
                                    || (item.photoUrl != null && !item.photoUrl.isEmpty())) {
                                newItems.add(item);
                            }
                        }

                        Collections.sort(newItems, (m1, m2) -> {
                            if (m1.postedIso8601 == null && m2.postedIso8601 == null)
                                return 0;
                            if (m1.postedIso8601 == null)
                                return -1;
                            if (m2.postedIso8601 == null)
                                return 1;
                            return m1.postedIso8601.compareTo(m2.postedIso8601);
                        });

                        mainHandler.post(() -> {
                            if (!isFragmentSafe()) return;
                            if (beforeTimestamp == null) {
                                boolean wasNearBottom = true;
                                if (!messageList.isEmpty() && recyclerMessages.getLayoutManager() instanceof LinearLayoutManager) {
                                    int lastVisible = ((LinearLayoutManager) recyclerMessages.getLayoutManager())
                                            .findLastVisibleItemPosition();
                                    wasNearBottom = lastVisible >= messageList.size() - 3;
                                }

                                String prevLastKey = null;
                                int prevReadCount = 0;
                                int prevNonPendingCount = 0;
                                for (MessageAdapter.MessageItem existing : messageList) {
                                    if (!existing.isPending) {
                                        prevNonPendingCount++;
                                        if (existing.isRead) prevReadCount++;
                                        prevLastKey = (existing.messageLink != null && !existing.messageLink.isEmpty())
                                                ? existing.messageLink
                                                : existing.postedIso8601;
                                    }
                                }
                                String newLastKey = null;
                                int newReadCount = 0;
                                for (MessageAdapter.MessageItem ni : newItems) {
                                    if (ni.isRead) newReadCount++;
                                    newLastKey = (ni.messageLink != null && !ni.messageLink.isEmpty())
                                            ? ni.messageLink
                                            : ni.postedIso8601;
                                }

                                boolean hasNewMessages = (newItems.size() != prevNonPendingCount)
                                        || !java.util.Objects.equals(prevLastKey, newLastKey);
                                boolean readStateChanged = newReadCount != prevReadCount;

                                if (silent && !hasNewMessages && !readStateChanged) {
                                    return;
                                }

                                boolean wasEmpty = messageList.isEmpty();
                                messageList.clear();
                                messageList.addAll(newItems);
                                injectPendingMessageIfAny();
                                if (!newItems.isEmpty()) {
                                    oldestMessageTimestamp = newItems.get(0).postedIso8601;
                                }
                                messageAdapter.notifyDataSetChanged();
                                if (!messageList.isEmpty() && (!silent || wasEmpty || (hasNewMessages && wasNearBottom))) {
                                    recyclerMessages.scrollToPosition(messageList.size() - 1);
                                }
                                if (!silent || hasNewMessages) {
                                    sendReadReceipt();
                                }
                            } else if (!newItems.isEmpty()) {
                                messageList.addAll(0, newItems);
                                oldestMessageTimestamp = newItems.get(0).postedIso8601;
                                messageAdapter.notifyItemRangeInserted(0, newItems.size());
                            }
                            visibleMessagesCount = messageList.size();
                        });
                    }
                } catch (Exception e) {
                    AppLogger.log(TAG, "Error in fetchMessages response processing", e);
                }
            }
        });
    }

    private void sendMessage() {
        String text = editMessage.getText() != null ? editMessage.getText().toString().trim() : "";
        if (text.isEmpty())
            return;

        editMessage.setEnabled(false);
        btnSend.setEnabled(false);

        if (conversationLink == null || conversationLink.isEmpty()) {
            if (otherUserId != null && !otherUserId.isEmpty()) {
                startNewConversation(otherUserId, () -> performSendMessage(text));
            } else {
                Toast.makeText(context(), R.string.error_convo_not_initialized, Toast.LENGTH_SHORT).show();

                editMessage.setEnabled(true);
                btnSend.setEnabled(true);
            }
            return;
        }
        performSendMessage(text);
    }

    private void queueAutoMessage() {
        String text = editMessage.getText() != null ? editMessage.getText().toString().trim() : "";
        if (text.isEmpty()) {
            Toast.makeText(context(), R.string.hint_enter_message_queue, Toast.LENGTH_SHORT).show();

            return;
        }

        if (otherUserId == null || otherUserId.isEmpty()) {
            Toast.makeText(context(), R.string.no_user_id_provided, Toast.LENGTH_SHORT).show();

            return;
        }

        try {
            AppPrefs prefs = AppPrefs.getInstance(requireContext());
            String pendingJson = prefs.getString(ApiConstants.KEY_PENDING_AUTO_MESSAGES, "{}");
            JSONObject pendingMap = new JSONObject(pendingJson);

            JSONObject autoMsg = new JSONObject();
            autoMsg.put("text", text);
            autoMsg.put("convoLink", conversationLink != null ? conversationLink : "");

            pendingMap.put(otherUserId, autoMsg);
            prefs.edit().putString(ApiConstants.KEY_PENDING_AUTO_MESSAGES, pendingMap.toString()).apply();

            Toast.makeText(context(), R.string.message_queued, Toast.LENGTH_SHORT).show();

            editMessage.setText("");
            fetchMessages(null); // Refresh to show pending message
        } catch (Exception e) {
            Toast.makeText(context(), R.string.failed_to_queue, Toast.LENGTH_SHORT).show();

        }
    }

    private void performSendMessage(String text) {
        JSONObject payload = new JSONObject();
        try {
            payload.put("text", text);
            payload.put("ephemeral", isEphemeral);
        } catch (Exception ignored) {
        }

        RequestBody body = RequestBody.create(payload.toString(),
                MediaType.parse("application/vnd.jalf.convo.newmessage.text+json"));

        Request request = new Request.Builder()
                .url(getAbsoluteUrl(conversationLink))
                .post(body)
                .addHeader("Cookie", fullCookie)
                .addHeader("x-csrftoken", suid)
                .addHeader("User-Agent", ApiConstants.USER_AGENT)
                .build();

        client.newCall(request).enqueue(new Callback() {
            @Override
            public void onFailure(@NonNull Call call, @NonNull IOException e) {
                mainHandler.post(() -> {
                    if (!isFragmentSafe()) return;
                    editMessage.setEnabled(true);
                    btnSend.setEnabled(true);
                    Toast.makeText(context(), R.string.failed_to_send, Toast.LENGTH_SHORT).show();

                });
            }

            @Override
            public void onResponse(@NonNull Call call, @NonNull Response response) throws IOException {
                try (Response r = response) {
                    mainHandler.post(() -> {
                        if (!isFragmentSafe()) return;
                        editMessage.setEnabled(true);
                        btnSend.setEnabled(true);
                        if (r.isSuccessful()) {
                            editMessage.setText("");
                            fetchMessages(null);
                        } else {
                            Toast.makeText(context(), R.string.error_sending, Toast.LENGTH_SHORT).show();

                        }
                    });
                }
            }
        });
    }

    private void updateButtonStates() {
        String text = editMessage.getText() != null ? editMessage.getText().toString().trim() : "";
        boolean hasText = !text.isEmpty();
        btnSend.setEnabled(hasText);
        btnQueueMessage.setEnabled(hasText);
        btnGeminiGenerate.setEnabled(hasText || true); // Keep Gemini enabled for brainstorming? Let's say yes but
                                                       // usually it needs context.
        // User only specified send and queue buttons.
    }

    private void updateAiButtonVisibility() {
        if (getContext() == null || btnGeminiGenerate == null) return;
        AppPrefs prefs = AppPrefs.getInstance(getContext());
        boolean isAiUnlocked = prefs.getBoolean(ApiConstants.KEY_AI_UNLOCKED, false);

        btnGeminiGenerate.setVisibility(View.VISIBLE);
        if (isAiUnlocked) {
            btnGeminiGenerate.setIconResource(R.drawable.ic_sparkle_24);
            btnGeminiGenerate.setContentDescription(getString(R.string.assistant_panel_title));
        } else {
            btnGeminiGenerate.setIconResource(R.drawable.ic_bolt_24);
            btnGeminiGenerate.setContentDescription(getString(R.string.quick_responses_title));
        }
    }

    private synchronized void acquireAiWakeLock() {
        try {
            if (aiWakeLock == null) {
                Context ctx = context();
                if (ctx != null) {
                    android.os.PowerManager pm = (android.os.PowerManager) ctx.getApplicationContext()
                            .getSystemService(Context.POWER_SERVICE);
                    if (pm != null) {
                        aiWakeLock = pm.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK,
                                "JalfNotifier:AiGenerationWakeLock");
                        aiWakeLock.setReferenceCounted(false);
                    }
                }
            }
            if (aiWakeLock != null && !aiWakeLock.isHeld()) {
                // 3-minute safety timeout in case of unexpected hang
                aiWakeLock.acquire(3 * 60 * 1000L);
            }
        } catch (Exception e) {
            AppLogger.log(TAG, "Failed to acquire AI WakeLock", e);
        }
    }

    private synchronized void releaseAiWakeLock() {
        try {
            if (aiWakeLock != null && aiWakeLock.isHeld()) {
                aiWakeLock.release();
            }
        } catch (Exception e) {
            AppLogger.log(TAG, "Failed to release AI WakeLock", e);
        }
    }

    private void updateKeepScreenOnFlag(boolean keepOn) {
        try {
            if (getActivity() != null && getActivity().getWindow() != null) {
                if (keepOn) {
                    getActivity().getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                } else {
                    getActivity().getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                }
            }
            if (assistantDialog != null && assistantDialog.getWindow() != null) {
                if (keepOn) {
                    assistantDialog.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                } else {
                    assistantDialog.getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                }
            }
            if (assistantSheetView != null) {
                assistantSheetView.setKeepScreenOn(keepOn);
            }
        } catch (Exception ignored) {
        }
    }

    private void setAiGeneratingState(boolean generating, String status) {
        isAiGenerating = generating;
        if (generating) {
            pendingAiError = null;
            acquireAiWakeLock();
            if (status != null) {
                currentGeneratingStatus = status;
            }
        } else {
            releaseAiWakeLock();
            currentGeneratingStatus = null;
            currentStreamingPreview = "";
        }
        mainHandler.post(() -> {
            if (btnGeminiGenerate != null) {
                btnGeminiGenerate.setEnabled(true);
            }
            if (generating) {
                if (assistantDialog == null || !assistantDialog.isShowing()) {
                    showAssistantBottomSheet();
                } else {
                    BottomSheetUtils.expand(assistantDialog);
                }
            }
            updateKeepScreenOnFlag(generating);
            if (assistantSheetView != null) {
                View loadingLayout = assistantSheetView.findViewById(R.id.layout_assistant_loading);
                com.google.android.material.progressindicator.LinearProgressIndicator progressBar =
                        assistantSheetView.findViewById(R.id.progress_assistant_loading);
                TextView txtStatus = assistantSheetView.findViewById(R.id.txt_assistant_loading_status);
                TextView txtPreview = assistantSheetView.findViewById(R.id.txt_assistant_streaming_preview);
                View cancelBtn = assistantSheetView.findViewById(R.id.btn_assistant_cancel);
                View errorLayout = assistantSheetView.findViewById(R.id.layout_assistant_error);
                View btnIntro = assistantSheetView.findViewById(R.id.btn_action_intro);
                View btnMore = assistantSheetView.findViewById(R.id.btn_get_more_answers);

                if (loadingLayout != null) {
                    loadingLayout.setVisibility(generating ? View.VISIBLE : View.GONE);
                }
                if (progressBar != null) {
                    if (generating) {
                        // Force restart of Material indeterminate animation after background/resume
                        progressBar.setVisibility(View.GONE);
                        progressBar.setIndeterminate(true);
                        progressBar.setVisibility(View.VISIBLE);
                        progressBar.show();
                    } else {
                        progressBar.hide();
                    }
                }
                if (txtPreview != null) {
                    if (generating) {
                        String preview = currentStreamingPreview;
                        if (preview != null && !preview.isEmpty()) {
                            txtPreview.setText(preview);
                            txtPreview.setVisibility(View.VISIBLE);
                        } else {
                            txtPreview.setText("");
                            txtPreview.setVisibility(View.GONE);
                        }
                    } else {
                        txtPreview.setText("");
                        txtPreview.setVisibility(View.GONE);
                    }
                }
                if (cancelBtn != null) {
                    cancelBtn.setVisibility(generating ? View.VISIBLE : View.GONE);
                    if (generating) {
                        cancelBtn.setOnClickListener(v -> {
                            if (activeAiCall != null && !activeAiCall.isCanceled()) {
                                activeAiCall.cancel();
                            }
                            setAiGeneratingState(false, null);
                        });
                    }
                }
                if (errorLayout != null && generating) {
                    errorLayout.setVisibility(View.GONE);
                }
                if (txtStatus != null && status != null) {
                    txtStatus.setText(status);
                }
                if (btnIntro != null) btnIntro.setEnabled(!generating);
                if (btnMore != null) btnMore.setEnabled(!generating);
            }
        });
    }
    /** Returns a random item from a string-array resource. */
    private String randomLoadingMessage(int arrayResId) {
        String[] items = getResources().getStringArray(arrayResId);
        if (items.length == 0) return "";
        return items[new java.util.Random().nextInt(items.length)];
    }

    private void injectPendingMessageIfAny() {
        if (otherUserId == null || otherUserId.isEmpty())
            return;
        try {
            AppPrefs prefs = AppPrefs.getInstance(requireContext());
            String pendingJson = prefs.getString(ApiConstants.KEY_PENDING_AUTO_MESSAGES, "{}");
            JSONObject pendingMap = new JSONObject(pendingJson);
            if (pendingMap.has(otherUserId)) {
                JSONObject autoMsg = pendingMap.getJSONObject(otherUserId);
                MessageAdapter.MessageItem pendingItem = new MessageAdapter.MessageItem();
                pendingItem.text = autoMsg.optString("text");
                pendingItem.fromUserLink = "/rest/profiles/" + myUserId; // Local dummy
                pendingItem.isPending = true;
                messageList.add(pendingItem);
            }
        } catch (Exception ignored) {
        }
    }

    private void restorePendingMessage(MessageAdapter.MessageItem item) {
        if (otherUserId == null || otherUserId.isEmpty())
            return;
        try {
            AppPrefs prefs = AppPrefs.getInstance(requireContext());
            String pendingJson = prefs.getString(ApiConstants.KEY_PENDING_AUTO_MESSAGES, "{}");
            JSONObject pendingMap = new JSONObject(pendingJson);
            if (pendingMap.has(otherUserId)) {
                pendingMap.remove(otherUserId);
                prefs.edit().putString(ApiConstants.KEY_PENDING_AUTO_MESSAGES, pendingMap.toString()).apply();

                editMessage.setText(item.text);
                fetchMessages(null); // Refresh UI
            }
        } catch (Exception ignored) {
        }
    }

    private void showPhotoPicker() {
        BottomSheetDialog dialog = new BottomSheetDialog(context());
        BottomSheetUtils.setupFullHeight(dialog);
        View view = getLayoutInflater().inflate(R.layout.bottom_sheet_photo_picker, null);
        dialog.setContentView(view);

        AutoCompleteTextView spinnerAlbums = view.findViewById(R.id.spinner_albums);
        View progress = view.findViewById(R.id.progress_photos);
        RecyclerView recyclerPickerPhotos = view.findViewById(R.id.recycler_picker_photos);

        recyclerPickerPhotos.setLayoutManager(new GridLayoutManager(context(), 3));
        List<PhotoPickerAdapter.PhotoItem> photoItems = new ArrayList<>();
        PhotoPickerAdapter adapter = new PhotoPickerAdapter(photoItems, photoLink -> {
            dialog.dismiss();
            sendPhoto(photoLink);
        });
        recyclerPickerPhotos.setAdapter(adapter);

        dialog.show();
        fetchAlbums(spinnerAlbums, progress, photoItems, adapter);
    }

    private void fetchAlbums(AutoCompleteTextView spinner, View progress, List<PhotoPickerAdapter.PhotoItem> photoItems,
            PhotoPickerAdapter adapter) {
        progress.setVisibility(View.VISIBLE);
        String url = ApiConstants.BASE_URL + "/rest/users/" + myUserId + "/photos/albums";

        Request request = new Request.Builder()
                .url(url)
                .addHeader("Cookie", fullCookie)
                .addHeader("x-csrftoken", suid)
                .addHeader("User-Agent", ApiConstants.USER_AGENT)
                .build();

        client.newCall(request).enqueue(new Callback() {
            @Override
            public void onFailure(@NonNull Call call, @NonNull IOException e) {
                mainHandler.post(() -> {
                    if (!isFragmentSafe()) return;
                    progress.setVisibility(View.GONE);
                });
            }

            @Override
            public void onResponse(@NonNull Call call, @NonNull Response response) throws IOException {
                try (Response r = response) {
                    if (r.isSuccessful() && r.body() != null) {
                        JSONObject root = new JSONObject(NetworkUtils.responseToString(r));
                        JSONArray items = root.optJSONArray("items");
                        if (items == null)
                            items = root.optJSONArray("user_photos_albums");
                        if (items == null)
                            items = root.optJSONArray("photos_albums");
                        if (items == null)
                            items = new JSONArray();

                        List<String> albumNames = new ArrayList<>();
                        List<String> albumLinks = new ArrayList<>();

                        for (int i = 0; i < items.length(); i++) {
                            JSONObject a = items.getJSONObject(i);
                            albumNames.add(a.optString("name", a.optString("description", "Album")));
                            String link = a.optString("user_photos_album_link");
                            if (link.isEmpty())
                                link = a.optString("user_photos_link");
                            albumLinks.add(link);
                        }

                        mainHandler.post(() -> {
                            if (!isFragmentSafe()) return;
                            progress.setVisibility(View.GONE);
                            if (!albumNames.isEmpty()) {
                                ArrayAdapter<String> spinAdapter = new ArrayAdapter<>(context(),
                                        android.R.layout.simple_dropdown_item_1line, albumNames);
                                spinner.setAdapter(spinAdapter);
                                spinner.setOnItemClickListener((parent, v, position, id) -> {
                                    fetchPhotosDialog(albumLinks.get(position), progress, photoItems, adapter);
                                });
                                // Automatically load first album
                                spinner.setText(albumNames.get(0), false);
                                fetchPhotosDialog(albumLinks.get(0), progress, photoItems, adapter);
                            }
                        });
                    } else {
                        mainHandler.post(() -> {
                            if (!isFragmentSafe()) return;
                            progress.setVisibility(View.GONE);
                        });
                    }
                } catch (Exception e) {
                    AppLogger.log(TAG, "Error in fetchAlbums onResponse", e);
                    mainHandler.post(() -> {
                        if (!isFragmentSafe()) return;
                        progress.setVisibility(View.GONE);
                    });
                }
            }
        });
    }

    private void fetchPhotosDialog(String albumLink, View progress, List<PhotoPickerAdapter.PhotoItem> photoItems,
            PhotoPickerAdapter adapter) {
        if (albumLink == null || albumLink.isEmpty())
            return;
        progress.setVisibility(View.VISIBLE);
        photoItems.clear();
        adapter.notifyDataSetChanged();

        String url = getAbsoluteUrl(albumLink);
        Request request = new Request.Builder()
                .url(url)
                .addHeader("Cookie", fullCookie)
                .addHeader("x-csrftoken", suid)
                .addHeader("User-Agent", ApiConstants.USER_AGENT)
                .build();

        client.newCall(request).enqueue(new Callback() {
            @Override
            public void onFailure(@NonNull Call call, @NonNull IOException e) {
                mainHandler.post(() -> {
                    if (!isFragmentSafe()) return;
                    progress.setVisibility(View.GONE);
                });
            }

            @Override
            public void onResponse(@NonNull Call call, @NonNull Response response) throws IOException {
                try (Response r = response) {
                    if (r.isSuccessful() && r.body() != null) {
                        JSONObject root = new JSONObject(NetworkUtils.responseToString(r));
                        JSONObject photosSelection = root.optJSONObject("photos_selection");
                        JSONArray items = null;

                        if (photosSelection != null) {
                            items = photosSelection.optJSONArray("photos");
                        }

                        if (items == null && root.has("items")) {
                            JSONArray rootItems = root.optJSONArray("items");
                            if (rootItems != null && rootItems.length() > 0) {
                                JSONObject firstItem = rootItems.optJSONObject(0);
                                if (firstItem != null && firstItem.has("photos_selection")) {
                                    JSONObject ps = firstItem.optJSONObject("photos_selection");
                                    if (ps != null) {
                                        items = ps.optJSONArray("photos");
                                    }
                                } else {
                                    items = rootItems;
                                }
                            }
                        }

                        if (items == null)
                            items = new JSONArray();

                        List<PhotoPickerAdapter.PhotoItem> newPhotos = new ArrayList<>();
                        for (int i = 0; i < items.length(); i++) {
                            JSONObject p = items.getJSONObject(i);
                            String photoLink = p.optString("photo_link");
                            String thumb = p.optString("image_uri",
                                    p.optString("image_link",
                                            p.optString("thumbnail_uri",
                                                    p.optString("thumbnail_link",
                                                            p.optString("thumb_url",
                                                                    p.optString("large_url", ""))))));

                            if (!photoLink.isEmpty()) {
                                newPhotos.add(new PhotoPickerAdapter.PhotoItem(photoLink, thumb));
                            } else if (!thumb.isEmpty()) {
                                // Some API versions might use the thumb URL itself if photoLink is missing
                                newPhotos.add(new PhotoPickerAdapter.PhotoItem(thumb, thumb));
                            }
                        }

                        mainHandler.post(() -> {
                            if (!isFragmentSafe()) return;
                            progress.setVisibility(View.GONE);
                            photoItems.addAll(newPhotos);
                            adapter.notifyDataSetChanged();
                        });
                    } else {
                        mainHandler.post(() -> {
                            if (!isFragmentSafe()) return;
                            progress.setVisibility(View.GONE);
                        });
                    }
                } catch (Exception e) {
                    AppLogger.log(TAG, "Error in fetchPhotosDialog onResponse", e);
                    mainHandler.post(() -> {
                        if (!isFragmentSafe()) return;
                        progress.setVisibility(View.GONE);
                    });
                }
            }
        });
    }

    private void sendPhoto(String photoLink) {
        if (conversationLink == null || conversationLink.isEmpty())
            return;

        JSONObject payload = new JSONObject();
        try {
            payload.put("photo_link", photoLink);
            payload.put("ephemeral", isEphemeral);
        } catch (Exception e) {
            AppLogger.log(TAG, "Error building payload in sendPhoto", e);
        }

        RequestBody body = RequestBody.create(payload.toString(),
                MediaType.parse("application/vnd.jalf.convo.newmessage.photo+json"));

        Request request = new Request.Builder()
                .url(getAbsoluteUrl(conversationLink))
                .post(body)
                .addHeader("Cookie", fullCookie)
                .addHeader("x-csrftoken", suid)
                .addHeader("User-Agent", ApiConstants.USER_AGENT)
                .build();

        client.newCall(request).enqueue(new Callback() {
            @Override
            public void onFailure(@NonNull Call call, @NonNull IOException e) {
                mainHandler.post(() -> {
                    if (!isFragmentSafe()) return;
                    Toast.makeText(context(), R.string.error_failed_to_send_photo, Toast.LENGTH_SHORT).show();
                });
            }

            @Override
            public void onResponse(@NonNull Call call, @NonNull Response response) throws IOException {
                try (Response r = response) {
                    if (r.isSuccessful()) {
                        mainHandler.post(() -> {
                            if (!isFragmentSafe()) return;
                            fetchMessages(null);
                        });
                    } else {
                        mainHandler.post(() -> {
                            if (!isFragmentSafe()) return;
                            Toast.makeText(context(), getString(R.string.error_sending_photo_code), Toast.LENGTH_SHORT).show();
                        });
                    }
                }
            }
        });
    }

    private void showFlirtPicker() {
        BottomSheetDialog dialog = new BottomSheetDialog(context());
        BottomSheetUtils.setupFullHeight(dialog);
        View view = getLayoutInflater().inflate(R.layout.bottom_sheet_flirt_picker, null);
        dialog.setContentView(view);

        ViewGroup root = view.findViewById(R.id.root_flirt_picker);
        MaterialButton btnBack = view.findViewById(R.id.btn_flirt_back);
        TextView txtSheetTitle = view.findViewById(R.id.txt_flirt_sheet_title);
        TextView txtHeader = view.findViewById(R.id.txt_flirt_category_header);
        View cardHeaderThumb = view.findViewById(R.id.card_flirt_header_thumb);
        ImageView imgHeaderThumb = view.findViewById(R.id.img_flirt_header_thumb);
        View progress = view.findViewById(R.id.progress_flirts);
        RecyclerView recyclerCategories = view.findViewById(R.id.recycler_flirt_categories);
        View containerChoices = view.findViewById(R.id.container_flirt_choices);
        RecyclerView recyclerFlirts = view.findViewById(R.id.recycler_picker_flirts);
        MaterialButton btnSendFlirt = view.findViewById(R.id.btn_send_flirt);

        List<FlirtTemplateItem> flirtItems = new ArrayList<>();
        FlirtTemplateAdapter choicesAdapter = new FlirtTemplateAdapter(flirtItems, flirtLink -> {
            if (btnSendFlirt != null) {
                btnSendFlirt.setEnabled(flirtLink != null && !flirtLink.isEmpty());
            }
        });
        recyclerFlirts.setLayoutManager(new LinearLayoutManager(context()));
        recyclerFlirts.setAdapter(choicesAdapter);

        if (btnSendFlirt != null) {
            btnSendFlirt.setOnClickListener(v -> {
                String selectedLink = choicesAdapter.getSelectedFlirtLink();
                if (selectedLink != null && !selectedLink.isEmpty()) {
                    dialog.dismiss();
                    sendFlirt(selectedLink);
                }
            });
        }

        Runnable showCategoriesStep = () -> {
            if (root != null) {
                androidx.transition.TransitionManager.beginDelayedTransition(root);
            }
            if (containerChoices != null) containerChoices.setVisibility(View.GONE);
            if (recyclerCategories != null) recyclerCategories.setVisibility(View.VISIBLE);
            if (btnBack != null) btnBack.setVisibility(View.GONE);
            if (txtSheetTitle != null) txtSheetTitle.setText(R.string.flirt_picker_title);
            if (txtHeader != null) txtHeader.setVisibility(View.GONE);
            if (cardHeaderThumb != null) cardHeaderThumb.setVisibility(View.GONE);
            if (progress != null) progress.setVisibility(View.GONE);
            choicesAdapter.clearSelection();
            if (btnSendFlirt != null) btnSendFlirt.setEnabled(false);
        };

        if (btnBack != null) {
            btnBack.setOnClickListener(v -> showCategoriesStep.run());
        }

        dialog.setOnKeyListener((d, keyCode, event) -> {
            if (keyCode == android.view.KeyEvent.KEYCODE_BACK
                    && event.getAction() == android.view.KeyEvent.ACTION_UP
                    && containerChoices != null
                    && containerChoices.getVisibility() == View.VISIBLE) {
                showCategoriesStep.run();
                return true;
            }
            return false;
        });

        List<FlirtCategoryItem> categoryItems = new ArrayList<>();
        FlirtCategoryAdapter categoryAdapter = new FlirtCategoryAdapter(categoryItems, category -> {
            if (root != null) {
                androidx.transition.TransitionManager.beginDelayedTransition(root);
            }
            if (recyclerCategories != null) recyclerCategories.setVisibility(View.GONE);
            if (containerChoices != null) containerChoices.setVisibility(View.VISIBLE);
            if (btnBack != null) btnBack.setVisibility(View.VISIBLE);
            if (txtSheetTitle != null) txtSheetTitle.setText(category.title);
            if (txtHeader != null) {
                txtHeader.setText(category.header);
                txtHeader.setVisibility(category.header.isEmpty() ? View.GONE : View.VISIBLE);
            }
            if (cardHeaderThumb != null && imgHeaderThumb != null) {
                if (category.imageUri != null && !category.imageUri.isEmpty()) {
                    cardHeaderThumb.setVisibility(View.VISIBLE);
                    Glide.with(context())
                            .load(getAbsoluteUrl(category.imageUri))
                            .centerCrop()
                            .into(imgHeaderThumb);
                } else {
                    cardHeaderThumb.setVisibility(View.GONE);
                }
            }
            choicesAdapter.clearSelection();
            if (btnSendFlirt != null) btnSendFlirt.setEnabled(false);
            fetchFlirtTemplates(category.link, progress, flirtItems, choicesAdapter);
        });
        recyclerCategories.setLayoutManager(new androidx.recyclerview.widget.GridLayoutManager(context(), 3));
        recyclerCategories.setAdapter(categoryAdapter);

        dialog.show();
        fetchFlirtCategories(progress, categoryItems, categoryAdapter);
    }

    private String getMyDisplayName() {
        if (getActivity() instanceof MainActivity) {
            String name = ((MainActivity) getActivity()).getMyName();
            if (name != null && !name.isEmpty()) {
                return name;
            }
        }
        return isFragmentSafe() ? SecurePrefs.get(context()).getString(ApiConstants.KEY_USERNAME, "") : "";
    }

    private void fetchFlirtCategories(View progress,
            List<FlirtCategoryItem> categoryItems, FlirtCategoryAdapter categoryAdapter) {
        progress.setVisibility(View.VISIBLE);
        String url = ApiConstants.BASE_URL + "/rest/flirt/categories";
        String lang = java.util.Locale.getDefault().getLanguage();
        String defaultTitle = isFragmentSafe() ? getString(R.string.tab_flirts) : "";

        Request request = new Request.Builder()
                .url(url)
                .addHeader("Cookie", fullCookie)
                .addHeader("x-csrftoken", suid)
                .addHeader("Accept-Language", lang)
                .addHeader("User-Agent", ApiConstants.USER_AGENT)
                .build();

        client.newCall(request).enqueue(new Callback() {
            @Override
            public void onFailure(@NonNull Call call, @NonNull IOException e) {
                mainHandler.post(() -> {
                    if (!isFragmentSafe()) return;
                    progress.setVisibility(View.GONE);
                });
            }

            @Override
            public void onResponse(@NonNull Call call, @NonNull Response response) throws IOException {
                try (Response r = response) {
                    if (r.isSuccessful() && r.body() != null) {
                        JSONObject root = new JSONObject(NetworkUtils.responseToString(r));
                        JSONArray categories = root.optJSONArray("categories");
                        if (categories == null) categories = new JSONArray();

                        List<FlirtCategoryItem> parsed = new ArrayList<>();
                        for (int i = 0; i < categories.length(); i++) {
                            JSONObject c = categories.getJSONObject(i);
                            String title = c.optString("title", defaultTitle);
                            String link = c.optString("flirt_category_link", "");
                            String header = c.optString("header", "");
                            String imageUri = c.optString("category_image_uri", "");
                            if (!link.isEmpty()) {
                                parsed.add(new FlirtCategoryItem(link, title, header, imageUri));
                            }
                        }

                        mainHandler.post(() -> {
                            if (!isFragmentSafe()) return;
                            progress.setVisibility(View.GONE);
                            categoryItems.clear();
                            categoryItems.addAll(parsed);
                            categoryAdapter.notifyDataSetChanged();
                        });
                    } else {
                        mainHandler.post(() -> {
                            if (!isFragmentSafe()) return;
                            progress.setVisibility(View.GONE);
                        });
                    }
                } catch (Exception e) {
                    AppLogger.log(TAG, "Error in fetchFlirtCategories", e);
                    mainHandler.post(() -> {
                        if (!isFragmentSafe()) return;
                        progress.setVisibility(View.GONE);
                    });
                }
            }
        });
    }

    private void fetchFlirtTemplates(String categoryLink, View progress, List<FlirtTemplateItem> flirtItems,
            FlirtTemplateAdapter adapter) {
        if (categoryLink == null || categoryLink.isEmpty()) return;
        progress.setVisibility(View.VISIBLE);
        flirtItems.clear();
        adapter.notifyDataSetChanged();
        String lang = java.util.Locale.getDefault().getLanguage();
        String senderName = getMyDisplayName();

        Request request = new Request.Builder()
                .url(getAbsoluteUrl(categoryLink))
                .addHeader("Cookie", fullCookie)
                .addHeader("x-csrftoken", suid)
                .addHeader("Accept-Language", lang)
                .addHeader("User-Agent", ApiConstants.USER_AGENT)
                .build();

        client.newCall(request).enqueue(new Callback() {
            @Override
            public void onFailure(@NonNull Call call, @NonNull IOException e) {
                mainHandler.post(() -> {
                    if (!isFragmentSafe()) return;
                    progress.setVisibility(View.GONE);
                });
            }

            @Override
            public void onResponse(@NonNull Call call, @NonNull Response response) throws IOException {
                try (Response r = response) {
                    if (r.isSuccessful() && r.body() != null) {
                        JSONObject root = new JSONObject(NetworkUtils.responseToString(r));
                        JSONArray arr = root.optJSONArray("flirt_messages");
                        if (arr == null) arr = new JSONArray();

                        List<FlirtTemplateItem> parsed = new ArrayList<>();
                        for (int i = 0; i < arr.length(); i++) {
                            JSONObject m = arr.getJSONObject(i);
                            String link = m.optString("flirt_link", "");
                            String tpl = m.optString("text_template", "");
                            String display = tpl.replace("%%USERNAME%%", senderName);
                            if (!link.isEmpty() && !display.isEmpty()) {
                                parsed.add(new FlirtTemplateItem(link, display));
                            }
                        }

                        mainHandler.post(() -> {
                            if (!isFragmentSafe()) return;
                            progress.setVisibility(View.GONE);
                            flirtItems.addAll(parsed);
                            adapter.notifyDataSetChanged();
                        });
                    } else {
                        mainHandler.post(() -> {
                            if (!isFragmentSafe()) return;
                            progress.setVisibility(View.GONE);
                        });
                    }
                } catch (Exception e) {
                    AppLogger.log(TAG, "Error in fetchFlirtTemplates", e);
                    mainHandler.post(() -> {
                        if (!isFragmentSafe()) return;
                        progress.setVisibility(View.GONE);
                    });
                }
            }
        });
    }

    private void sendFlirt(String flirtLink) {
        if (conversationLink == null || conversationLink.isEmpty()) {
            if (otherUserId != null && !otherUserId.isEmpty()) {
                startNewConversation(otherUserId, () -> sendFlirt(flirtLink));
            }
            return;
        }

        JSONObject payload = new JSONObject();
        try {
            payload.put("flirt_link", flirtLink);
            payload.put("ephemeral", isEphemeral);
        } catch (Exception e) {
            AppLogger.log(TAG, "Error building payload in sendFlirt", e);
        }

        RequestBody body = RequestBody.create(payload.toString(),
                MediaType.parse("application/vnd.jalf.convo.newmessage.flirt+json"));

        Request request = new Request.Builder()
                .url(getAbsoluteUrl(conversationLink))
                .post(body)
                .addHeader("Cookie", fullCookie)
                .addHeader("x-csrftoken", suid)
                .addHeader("User-Agent", ApiConstants.USER_AGENT)
                .build();

        client.newCall(request).enqueue(new Callback() {
            @Override
            public void onFailure(@NonNull Call call, @NonNull IOException e) {
                mainHandler.post(() -> {
                    if (!isFragmentSafe()) return;
                    Toast.makeText(context(), R.string.error_failed_to_send_flirt, Toast.LENGTH_SHORT).show();
                });
            }

            @Override
            public void onResponse(@NonNull Call call, @NonNull Response response) throws IOException {
                try (Response r = response) {
                    if (r.isSuccessful()) {
                        mainHandler.post(() -> {
                            if (!isFragmentSafe()) return;
                            fetchMessages(null);
                        });
                    } else {
                        mainHandler.post(() -> {
                            if (!isFragmentSafe()) return;
                            Toast.makeText(context(), R.string.error_failed_to_send_flirt, Toast.LENGTH_SHORT).show();
                        });
                    }
                }
            }
        });
    }

    private static class FlirtCategoryItem {
        final String link;
        final String title;
        final String header;
        final String imageUri;

        FlirtCategoryItem(String link, String title, String header, String imageUri) {
            this.link = link;
            this.title = title;
            this.header = header;
            this.imageUri = imageUri;
        }
    }

    private static class FlirtCategoryAdapter extends RecyclerView.Adapter<FlirtCategoryAdapter.CatVH> {
        interface OnCategoryClickListener {
            void onCategoryClick(FlirtCategoryItem category);
        }

        private final List<FlirtCategoryItem> items;
        private final OnCategoryClickListener listener;

        FlirtCategoryAdapter(List<FlirtCategoryItem> items, OnCategoryClickListener listener) {
            this.items = items;
            this.listener = listener;
        }

        @NonNull
        @Override
        public CatVH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View v = LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.item_flirt_category, parent, false);
            return new CatVH(v);
        }

        @Override
        public void onBindViewHolder(@NonNull CatVH holder, int position) {
            FlirtCategoryItem item = items.get(position);
            holder.title.setText(item.title);
            if (item.imageUri != null && !item.imageUri.isEmpty()) {
                String fullUrl = item.imageUri.startsWith("http")
                        ? item.imageUri
                        : ApiConstants.BASE_URL + item.imageUri;
                Glide.with(holder.itemView.getContext())
                        .load(fullUrl)
                        .centerCrop()
                        .placeholder(R.drawable.ic_poke_24)
                        .error(R.drawable.ic_poke_24)
                        .into(holder.image);
            } else {
                holder.image.setImageResource(R.drawable.ic_poke_24);
            }
            holder.itemView.setOnClickListener(v -> {
                if (listener != null) {
                    listener.onCategoryClick(item);
                }
            });
        }

        @Override
        public int getItemCount() {
            return items.size();
        }

        static class CatVH extends RecyclerView.ViewHolder {
            final ImageView image;
            final TextView title;

            CatVH(@NonNull View itemView) {
                super(itemView);
                image = itemView.findViewById(R.id.img_flirt_category);
                title = itemView.findViewById(R.id.txt_flirt_category_title);
            }
        }
    }

    private static class FlirtTemplateItem {
        final String flirtLink;
        final String text;

        FlirtTemplateItem(String flirtLink, String text) {
            this.flirtLink = flirtLink;
            this.text = text;
        }
    }

    private static class FlirtTemplateAdapter extends RecyclerView.Adapter<FlirtTemplateAdapter.VH> {
        interface OnFlirtSelectListener {
            void onFlirtSelected(String flirtLink);
        }

        private final List<FlirtTemplateItem> items;
        private final OnFlirtSelectListener listener;
        private int selectedPosition = RecyclerView.NO_POSITION;

        FlirtTemplateAdapter(List<FlirtTemplateItem> items, OnFlirtSelectListener listener) {
            this.items = items;
            this.listener = listener;
        }

        void clearSelection() {
            int prev = selectedPosition;
            selectedPosition = RecyclerView.NO_POSITION;
            if (prev != RecyclerView.NO_POSITION) {
                notifyItemChanged(prev);
            }
        }

        String getSelectedFlirtLink() {
            if (selectedPosition >= 0 && selectedPosition < items.size()) {
                return items.get(selectedPosition).flirtLink;
            }
            return null;
        }

        @NonNull
        @Override
        public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            Context ctx = parent.getContext();
            com.google.android.material.card.MaterialCardView card = new com.google.android.material.card.MaterialCardView(ctx);
            RecyclerView.LayoutParams lp = new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            int marginV = Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 5, ctx.getResources().getDisplayMetrics()));
            lp.setMargins(0, marginV, 0, marginV);
            card.setLayoutParams(lp);
            card.setClickable(true);
            card.setFocusable(true);
            card.setCardElevation(0f);
            float radius = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 14, ctx.getResources().getDisplayMetrics());
            card.setRadius(radius);

            TextView tv = new TextView(ctx);
            int padH = Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 16, ctx.getResources().getDisplayMetrics()));
            int padV = Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 14, ctx.getResources().getDisplayMetrics()));
            tv.setPadding(padH, padV, padH, padV);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            card.addView(tv);
            return new VH(card, tv);
        }

        @Override
        public void onBindViewHolder(@NonNull VH holder, int position) {
            FlirtTemplateItem item = items.get(position);
            boolean isSelected = position == selectedPosition;
            holder.tv.setText(item.text);

            Context ctx = holder.card.getContext();
            int strokeThin = Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 1, ctx.getResources().getDisplayMetrics()));
            int strokeThick = Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 2, ctx.getResources().getDisplayMetrics()));

            if (isSelected) {
                holder.card.setCardBackgroundColor(com.google.android.material.color.MaterialColors.getColor(
                        holder.card, com.google.android.material.R.attr.colorSecondaryContainer));
                holder.card.setStrokeWidth(strokeThick);
                holder.card.setStrokeColor(com.google.android.material.color.MaterialColors.getColor(
                        holder.card, com.google.android.material.R.attr.colorPrimary));
                holder.tv.setTextColor(com.google.android.material.color.MaterialColors.getColor(
                        holder.card, com.google.android.material.R.attr.colorOnSecondaryContainer));
                holder.tv.setTypeface(null, android.graphics.Typeface.BOLD);
            } else {
                holder.card.setCardBackgroundColor(com.google.android.material.color.MaterialColors.getColor(
                        holder.card, com.google.android.material.R.attr.colorSurfaceContainerHigh));
                holder.card.setStrokeWidth(strokeThin);
                holder.card.setStrokeColor(com.google.android.material.color.MaterialColors.getColor(
                        holder.card, com.google.android.material.R.attr.colorOutlineVariant));
                holder.tv.setTextColor(com.google.android.material.color.MaterialColors.getColor(
                        holder.card, com.google.android.material.R.attr.colorOnSurface));
                holder.tv.setTypeface(null, android.graphics.Typeface.NORMAL);
            }

            holder.itemView.setOnClickListener(v -> {
                int currentPos = holder.getAdapterPosition();
                if (currentPos == RecyclerView.NO_POSITION) return;
                int prev = selectedPosition;
                if (selectedPosition == currentPos) {
                    selectedPosition = RecyclerView.NO_POSITION;
                } else {
                    selectedPosition = currentPos;
                }
                if (prev != RecyclerView.NO_POSITION) {
                    notifyItemChanged(prev);
                }
                notifyItemChanged(currentPos);
                if (listener != null) {
                    listener.onFlirtSelected(getSelectedFlirtLink());
                }
            });
        }

        @Override
        public int getItemCount() {
            return items.size();
        }

        static class VH extends RecyclerView.ViewHolder {
            final com.google.android.material.card.MaterialCardView card;
            final TextView tv;

            VH(@NonNull com.google.android.material.card.MaterialCardView card, TextView tv) {
                super(card);
                this.card = card;
                this.tv = tv;
            }
        }
    }

    private void checkTokenAndGenerate(boolean isReply) {
        AppPrefs prefs = AppPrefs.getInstance(context());
        String savedToken = prefs.getString(ApiConstants.KEY_AI_TOKEN, "").trim();
        if (savedToken.isEmpty() && ApiConstants.GEMINI_API_KEY.isEmpty()) {
            android.widget.Toast.makeText(context(), R.string.gemini_error_no_token,
                    android.widget.Toast.LENGTH_LONG).show();
            startActivity(new android.content.Intent(context(), SettingsIntelligenceActivity.class));
            return;
        }
        onGeminiGenerate(isReply);
    }

    private void onGeminiGenerate(boolean isReply) {
        if (otherUserId == null || otherUserId.isEmpty())
            return;

        setAiGeneratingState(true, isReply ? randomLoadingMessage(R.array.gemini_status_replies) : randomLoadingMessage(R.array.gemini_status_intros));

        String history = "";
        if (isReply || (lastDraftToRefine != null && !lastDraftToRefine.isEmpty())) {
            StringBuilder sb = new StringBuilder();
            int start = Math.max(0, messageList.size() - 10);
            for (int i = start; i < messageList.size(); i++) {
                MessageAdapter.MessageItem item = messageList.get(i);
                if (item.text == null || item.text.isEmpty())
                    continue;

                String senderLabel = (item.fromUserLink != null && item.fromUserLink.contains(myUserId)) ? "[Moi]"
                        : ("[" + (otherName != null && !otherName.isEmpty() ? otherName : "L'autre") + "]");
                sb.append(senderLabel).append(": ").append(item.text).append("\n");
            }
            history = sb.toString();
        }
        final String finalHistory = history;

        // 1. Fetch current user's profile first
        AppPrefs prefs = AppPrefs.getInstance(context());
        String myUserId = prefs.getString(ApiConstants.KEY_USER_ID, "");
        if (myUserId.isEmpty()) {
            fetchOtherProfileOnly(finalHistory);
            return;
        }

        // 1. Check cache first
        JSONObject myCached = myUserId.isEmpty() ? null : ProfileCacheManager.getInstance().getProfile(myUserId);
        JSONObject otherCached = ProfileCacheManager.getInstance().getProfile(otherUserId);

        if (otherCached != null && (myUserId.isEmpty() || myCached != null)) {
            AppLogger.log(TAG, "Using cached profiles for Gemini");
            callGeminiApi(myCached, otherCached, finalHistory, null);
            return;
        }

        if (myCached != null) {
            fetchOtherProfile(myCached, finalHistory);
            return;
        }

        String myUrl = ApiConstants.BASE_URL + "/rest/users/" + myUserId;
        Request myRequest = new Request.Builder()
                .url(myUrl)
                .addHeader("Cookie", fullCookie)
                .addHeader("x-csrftoken", suid)
                .addHeader("User-Agent", ApiConstants.USER_AGENT)
                .build();

        client.newCall(myRequest).enqueue(new Callback() {
            @Override
            public void onFailure(@NonNull Call call, @NonNull IOException e) {
                // If my profile fails, try to continue with other profile only
                fetchOtherProfileOnly(finalHistory);
            }

            @Override
            public void onResponse(@NonNull Call call, @NonNull Response response) throws IOException {
                try (Response r = response) {
                    JSONObject myProfile = null;
                    if (r.isSuccessful() && r.body() != null) {
                        myProfile = new JSONObject(NetworkUtils.responseToString(r));
                        ProfileCacheManager.getInstance().putProfile(context(), myUserId, myProfile);
                    }
                    final JSONObject finalMyProfile = myProfile;
                    fetchOtherProfile(finalMyProfile, finalHistory);
                } catch (Exception e) {
                    AppLogger.log(TAG, "Error fetching my profile details", e);
                    fetchOtherProfileOnly(finalHistory);
                }
            }
        });
    }

    private void fetchOtherProfileOnly(String history) {
        fetchOtherProfile(null, history);
    }

    private void fetchOtherProfile(JSONObject myProfile, String history) {
        String url = ApiConstants.BASE_URL + "/rest/users/" + otherUserId;
        Request request = new Request.Builder()
                .url(url)
                .addHeader("Cookie", fullCookie)
                .addHeader("x-csrftoken", suid)
                .addHeader("User-Agent", ApiConstants.USER_AGENT)
                .build();

        client.newCall(request).enqueue(new Callback() {
            @Override
            public void onFailure(@NonNull Call call, @NonNull IOException e) {
                mainHandler.post(() -> {
                    setAiGeneratingState(false, null);
                    if (!isFragmentSafe()) return;
                    Toast.makeText(context(), R.string.error_fetching_profile_ai, Toast.LENGTH_SHORT).show();
                });
            }

            @Override
            public void onResponse(@NonNull Call call, @NonNull Response response) throws IOException {
                try (Response r = response) {
                    if (r.isSuccessful() && r.body() != null) {
                        JSONObject otherProfile = new JSONObject(NetworkUtils.responseToString(r));
                        ProfileCacheManager.getInstance().putProfile(context(), otherUserId, otherProfile);

                        String onlineVal = otherProfile.optString("online", "0");
                        boolean isOnline = "1".equals(onlineVal) || otherProfile.optBoolean("online", false)
                                || otherProfile.optBoolean("is_online", false);
                        mainHandler.post(() -> {
                            if (isFragmentSafe() && imgOnlineIndicator != null) {
                                imgOnlineIndicator.setVisibility(isOnline ? View.VISIBLE : View.GONE);
                            }
                        });

                        callGeminiApi(myProfile, otherProfile, history, null);
                    } else {
                        mainHandler.post(() -> {
                            setAiGeneratingState(false, null);
                            if (!isFragmentSafe()) return;
                            Toast.makeText(context(), R.string.error_fetching_profile, Toast.LENGTH_SHORT).show();
                        });
                    }
                } catch (Exception e) {
                    AppLogger.log(TAG, "Error fetching other profile details", e);
                    setAiGeneratingState(false, null);
                }
            }
        });
    }

    private void onGeminiGenerateSpecific(MessageAdapter.MessageItem item) {
        String specificMessage = item.text;
        setAiGeneratingState(true, randomLoadingMessage(R.array.gemini_status_targeted));

        AppPrefs prefs = AppPrefs.getInstance(context());
        JSONObject myCached = myUserId.isEmpty() ? null : ProfileCacheManager.getInstance().getProfile(myUserId);
        JSONObject otherCached = ProfileCacheManager.getInstance().getProfile(otherUserId);

        boolean forceNetwork = (myCached == null && !myUserId.isEmpty()) || otherCached == null;
        StringBuilder sb = new StringBuilder();
        int count = Math.min(messageList.size(), 10);
        for (int i = Math.max(0, messageList.size() - count); i < messageList.size(); i++) {
            MessageAdapter.MessageItem mi = messageList.get(i);
            if (mi.isPending)
                continue;
            boolean isMine = mi.fromUserLink != null && mi.fromUserLink.endsWith("/" + myUserId);
            sb.append(isMine ? "Moi: " : "L'autre: ").append(mi.text).append("\n");
        }
        String finalHistory = sb.toString();

        if (!forceNetwork) {
            try {
                Log.d(TAG, "Using cached profiles for Gemini (Contextual)");
                callGeminiApi(myCached, otherCached, finalHistory, specificMessage);
            } catch (Exception e) {
                AppLogger.log(TAG, "Error using cached profiles for context AI", e);
                forceNetwork = true;
            }
        }

        if (forceNetwork) {
            if (otherUserId == null || otherUserId.isEmpty()) {
                setAiGeneratingState(false, null);
                return;
            }
            // Inline fetch to avoid disrupting original fetchOtherProfile signature
            String url = ApiConstants.BASE_URL + "/rest/users/" + otherUserId;
            okhttp3.Request request = new okhttp3.Request.Builder()
                    .url(url)
                    .addHeader("Cookie", fullCookie)
                    .addHeader("x-csrftoken", suid)
                    .addHeader("User-Agent", ApiConstants.USER_AGENT)
                    .build();

            client.newCall(request).enqueue(new okhttp3.Callback() {
                @Override
                public void onFailure(@NonNull okhttp3.Call call, @NonNull java.io.IOException e) {
                    mainHandler.post(() -> {
                        setAiGeneratingState(false, null);
                        if (!isFragmentSafe()) return;
                        Toast.makeText(context(), R.string.error_fetching_profile_ai, Toast.LENGTH_SHORT).show();
                    });
                }

                @Override
                public void onResponse(@NonNull okhttp3.Call call, @NonNull okhttp3.Response response)
                        throws java.io.IOException {
                    try (okhttp3.Response r = response) {
                        if (r.isSuccessful() && r.body() != null) {
                            try {
                                JSONObject fetchedOther = new JSONObject(NetworkUtils.responseToString(r));
                                ProfileCacheManager.getInstance().putProfile(context(), otherUserId, fetchedOther);

                                String onlineVal = fetchedOther.optString("online", "0");
                                boolean isOnline = "1".equals(onlineVal) || fetchedOther.optBoolean("online", false)
                                        || fetchedOther.optBoolean("is_online", false);
                                mainHandler.post(() -> {
                                    if (isFragmentSafe() && imgOnlineIndicator != null) {
                                        imgOnlineIndicator.setVisibility(isOnline ? View.VISIBLE : View.GONE);
                                    }
                                });

                                callGeminiApi(myCached, fetchedOther, finalHistory, specificMessage);
                            } catch (Exception e) {
                                mainHandler.post(() -> {
                                    setAiGeneratingState(false, null);
                                    if (!isFragmentSafe()) return;
                                    Toast.makeText(context(), R.string.error_parsing_profile, Toast.LENGTH_SHORT).show();
                                });
                            }
                        } else {
                            mainHandler.post(() -> {
                                setAiGeneratingState(false, null);
                                if (!isFragmentSafe()) return;
                                Toast.makeText(context(), R.string.error_fetching_profile, Toast.LENGTH_SHORT).show();
                            });
                        }
                    } catch (Exception e) {
                        AppLogger.log(TAG, "Error executing context AI on response callback", e);
                        setAiGeneratingState(false, null);
                    }
                }
            });
        }
    }

    private String formatProfileForPrompt(JSONObject profile) {
        if (profile == null) return "";
        StringBuilder sb = new StringBuilder();

        try {
            java.util.Iterator<String> keys = profile.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                Object value = profile.opt(key);
                if (value != null && !(value instanceof org.json.JSONObject)) {
                    String strValue = "";
                    if (value instanceof org.json.JSONArray) {
                        org.json.JSONArray arr = (org.json.JSONArray) value;
                        StringBuilder arrSb = new StringBuilder();
                        for (int i = 0; i < arr.length(); i++) {
                            if (arrSb.length() > 0) arrSb.append(", ");
                            arrSb.append(arr.optString(i));
                        }
                        strValue = arrSb.toString().trim();
                    } else {
                        strValue = value.toString().trim();
                    }
                    if (!strValue.isEmpty() && !strValue.equals("null")) {
                        sb.append(key).append(": ").append(strValue).append("\n");
                    }
                }
            }
        } catch (Exception e) {
            AppLogger.log(TAG, "Error formatting profile for prompt", e);
        }
        return sb.toString();
    }

    private String extractBestPhotoUrl(JSONObject photo) {
        if (photo == null) return "";
        String url = photo.optString("image_720x945_link", "");
        if (url.isEmpty()) url = photo.optString("thumbnail_uri", "");
        if (url.isEmpty()) url = photo.optString("image_144x189_link", "");
        return url;
    }

    private String fetchImageAsBase64(String urlStr) {
        try {
            if (urlStr.startsWith("/")) urlStr = ApiConstants.BASE_URL + urlStr;
            okhttp3.Request request = new okhttp3.Request.Builder().url(urlStr).build();
            try (okhttp3.Response response = client.newCall(request).execute()) {
                if (response.isSuccessful() && response.body() != null) {
                    byte[] bytes = response.body().bytes();
                    return android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP);
                }
            }
        } catch (Exception e) {
            AppLogger.log(TAG, "Failed to fetch image for base64: " + urlStr, e);
        }
        return null;
    }

    private String getLocalizedAiString(boolean isEnglish, int resId, Object... formatArgs) {
        Context ctx = context();
        if (ctx == null) return "";
        android.content.res.Configuration config = new android.content.res.Configuration(ctx.getResources().getConfiguration());
        config.setLocale(isEnglish ? java.util.Locale.ENGLISH : java.util.Locale.FRENCH);
        Context localizedContext = ctx.createConfigurationContext(config);
        return formatArgs.length > 0
                ? localizedContext.getString(resId, formatArgs)
                : localizedContext.getString(resId);
    }

    private void callGeminiApi(JSONObject myProfile, JSONObject otherProfile, String history,
            String specificContextMessage) {
        this.lastMyProfile = myProfile;
        this.lastOtherProfile = otherProfile;
        this.lastHistory = history;
        this.lastSpecificMessage = specificContextMessage;

        final String savedPrefsKey = getAiSuggestionsPrefsKey();
        Context currentCtx = context();
        final Context appContext = (currentCtx != null ? currentCtx.getApplicationContext() : null);

        AppPrefs prefs = AppPrefs.getInstance(context());
        String lang = prefs.getString(ApiConstants.KEY_GEMINI_LANGUAGE, "Français");
        String userPref = prefs.getString(ApiConstants.KEY_GEMINI_PREFERENCE, "");

        String savedConfigsJson = prefs.getString(ApiConstants.KEY_AI_CONFIGS, "[]");
        org.json.JSONArray configs;
        try {
            configs = new org.json.JSONArray(savedConfigsJson);
        } catch (Exception e) {
            configs = new org.json.JSONArray();
        }

        if (currentLlmIndex >= configs.length() && configs.length() > 0) {
            currentLlmIndex = 0; // wrap around or safety
        }

        org.json.JSONObject config = configs.optJSONObject(currentLlmIndex);
        if (config == null) config = new org.json.JSONObject();

        String model = config.optString("model", "models/gemini-1.5-flash");
        String savedToken = config.optString("token", "").trim();
        String endpoint = config.optString("endpoint", "https://generativelanguage.googleapis.com/v1beta/openai").trim();
        final boolean hasNextLlm = currentLlmIndex < configs.length() - 1;

        boolean isReply = specificContextMessage != null && !specificContextMessage.isEmpty();
        String templateKey = isReply ? ApiConstants.KEY_AI_REPLY_PROMPT_TEMPLATE : ApiConstants.KEY_AI_PROMPT_TEMPLATE;
        String template = prefs.getString(templateKey, "");
        if (template.trim().isEmpty()) {
            template = isReply ? getString(R.string.default_ai_reply_prompt) : getString(R.string.default_ai_intro_prompt);
        }

        String myProfileText = myProfile != null ? formatProfileForPrompt(myProfile) : "";
        String otherProfileText = otherProfile != null ? formatProfileForPrompt(otherProfile) : "";
        String historyText = history != null ? history : "";
        String specificMsgText = specificContextMessage != null ? specificContextMessage : "";

        String basePrompt = template
                .replace("{myProfile}", myProfileText)
                .replace("{otherProfile}", otherProfileText)
                .replace("{history}", historyText)
                .replace("{specificMessage}", specificMsgText);

        if (myProfile != null) {
            java.util.Iterator<String> keys = myProfile.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                Object value = myProfile.opt(key);
                String strValue = value != null ? value.toString() : "";
                String token1 = "{my" + key.substring(0, 1).toUpperCase() + key.substring(1) + "}";
                String token2 = "{my" + key + "}";
                basePrompt = basePrompt.replace(token1, strValue).replace(token2, strValue);
            }
        }

        if (otherProfile != null) {
            java.util.Iterator<String> keys = otherProfile.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                Object value = otherProfile.opt(key);
                String strValue = value != null ? value.toString() : "";
                String token1 = "{" + key + "}";
                basePrompt = basePrompt.replace(token1, strValue);
            }
        }

        boolean includeMainPicture = prefs.getBoolean(ApiConstants.KEY_AI_INCLUDE_PICTURE, false);
        boolean includeAllPictures = prefs.getBoolean(ApiConstants.KEY_AI_INCLUDE_ALL_PICTURES, false);
        boolean encodeBase64 = prefs.getBoolean(ApiConstants.KEY_AI_ENCODE_BASE64, false);

        boolean isEnglish = "English".equalsIgnoreCase(lang) || "Anglais".equalsIgnoreCase(lang);

        boolean isRefineDraft = lastDraftToRefine != null && !lastDraftToRefine.trim().isEmpty();
        if (isRefineDraft) {
            String draftHeader = getLocalizedAiString(isEnglish, R.string.ai_draft_refine_header, lastDraftToRefine.trim());
            basePrompt = draftHeader + "\n\n" + basePrompt;
        }

        String styleInstruction = "";
        switch (selectedAiTone) {
            case FORMAL:
                styleInstruction = getLocalizedAiString(isEnglish, R.string.ai_style_formal);
                break;
            case SHORTEN:
                styleInstruction = getLocalizedAiString(isEnglish, R.string.ai_style_shorten);
                break;
            case LONGER:
                styleInstruction = getLocalizedAiString(isEnglish, R.string.ai_style_longer);
                break;
            case CUSTOM:
                if (customAiToneText != null && !customAiToneText.trim().isEmpty()) {
                    styleInstruction = getLocalizedAiString(isEnglish, R.string.ai_style_custom, customAiToneText.trim());
                }
                break;
            case DEFAULT:
            default:
                break;
        }

        if (!styleInstruction.isEmpty()) {
            basePrompt = basePrompt.trim() + "\n" + styleInstruction;
        }

        String systemInstruction = "\n\nIMPORTANT: N'inclus aucun bloc de réflexion, de planification ou de chaîne de pensée. Ne sors absolument rien d'autre que le texte des messages finaux, sans guillemets, et sépare CHAQUE option EXACTEMENT par la chaîne '|||' sans rien d'autre.";
        String prompt = basePrompt.trim() + systemInstruction;
        String tokenToUse = savedToken.isEmpty() ? ApiConstants.GEMINI_API_KEY.trim() : savedToken;

        if (endpoint.endsWith("/")) {
            endpoint = endpoint.substring(0, endpoint.length() - 1);
        }

        String apiUrl = endpoint;
        if (!apiUrl.endsWith("/chat/completions")) {
            if (apiUrl.endsWith("/openai")) {
                apiUrl = apiUrl + "/chat/completions";
            } else if (apiUrl.contains("/v1")) {
                apiUrl = apiUrl + "/chat/completions";
            } else {
                apiUrl = apiUrl + "/v1/chat/completions";
            }
        }

        final String finalApiUrl = apiUrl;
        new Thread(() -> {
            JSONObject payload = new JSONObject();
            try {
                payload.put("model", model);
                payload.put("stream", true);

                JSONArray messages = new JSONArray();
                JSONObject message = new JSONObject();
                message.put("role", "user");

                if (includeMainPicture || includeAllPictures) {
                    JSONArray contentArray = new JSONArray();
                    JSONObject textPart = new JSONObject();
                    textPart.put("type", "text");
                    textPart.put("text", prompt);
                    contentArray.put(textPart);

                    java.util.List<String> imageUrls = new java.util.ArrayList<>();
                    if (includeAllPictures && otherProfile != null) {
                        JSONArray photos = otherProfile.optJSONArray("photos");
                        if (photos != null) {
                            for (int i = 0; i < photos.length(); i++) {
                                JSONObject p = photos.optJSONObject(i);
                                if (p != null) {
                                    String url = extractBestPhotoUrl(p);
                                    if (!url.isEmpty() && !imageUrls.contains(url)) imageUrls.add(url);
                                }
                            }
                        }
                    }
                    
                    if (imageUrls.isEmpty() && (includeMainPicture || includeAllPictures)) {
                        if (otherProfile != null) {
                            JSONObject photo = otherProfile.optJSONObject("photo");
                            if (photo != null) {
                                String url = extractBestPhotoUrl(photo);
                                if (!url.isEmpty() && !imageUrls.contains(url)) imageUrls.add(url);
                            }
                        }
                        if (imageUrls.isEmpty() && getArguments() != null) {
                            String argAvatar = getArguments().getString(ARG_AVATAR_URL);
                            if (argAvatar != null && !argAvatar.isEmpty() && !imageUrls.contains(argAvatar)) imageUrls.add(argAvatar);
                        }
                    }

                    for (String url : imageUrls) {
                        if (url.startsWith("/")) {
                            url = ApiConstants.BASE_URL + url;
                        }
                        
                        String finalUrl;
                        if (encodeBase64) {
                            String base64 = fetchImageAsBase64(url);
                            if (base64 == null || base64.isEmpty()) continue;
                            finalUrl = "data:image/jpeg;base64," + base64;
                        } else {
                            finalUrl = url;
                        }
                        
                        JSONObject imagePart = new JSONObject();
                        imagePart.put("type", "image_url");
                        JSONObject imageUrlObj = new JSONObject();
                        imageUrlObj.put("url", finalUrl);
                        imagePart.put("image_url", imageUrlObj);
                        contentArray.put(imagePart);
                    }

                    message.put("content", contentArray);
                } else {
                    message.put("content", prompt);
                }

                messages.put(message);
                payload.put("messages", messages);
            } catch (Exception ignored) {}

            RequestBody body = RequestBody.create(payload.toString(), MediaType.parse("application/json"));
            Request.Builder requestBuilder = new Request.Builder()
                    .url(finalApiUrl)
                    .post(body);

            if (!tokenToUse.isEmpty()) {
                requestBuilder.addHeader("Authorization", "Bearer " + tokenToUse);
            }

            Request request = requestBuilder.build();
            
            AppLogger.log(TAG, "Sending AI Request to: " + finalApiUrl);
            AppLogger.log(TAG, "AI Request Payload Length: " + payload.toString().length());

            okhttp3.OkHttpClient streamingClient = client.newBuilder()
                    .connectTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
                    .readTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
                    .writeTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
                    .build();

            activeAiCall = streamingClient.newCall(request);
            currentStreamingPreview = "";

            // Wire cancel button and reset streaming preview in the assistant sheet
            mainHandler.post(() -> {
                if (assistantSheetView != null) {
                    View cancelBtn = assistantSheetView.findViewById(R.id.btn_assistant_cancel);
                    if (cancelBtn != null) {
                        cancelBtn.setVisibility(View.VISIBLE);
                        cancelBtn.setOnClickListener(v -> {
                            okhttp3.Call c = activeAiCall;
                            if (c != null) c.cancel();
                            setAiGeneratingState(false, null);
                        });
                    }
                    TextView previewTxt = assistantSheetView.findViewById(R.id.txt_assistant_streaming_preview);
                    if (previewTxt != null) {
                        previewTxt.setText("");
                        previewTxt.setVisibility(View.GONE);
                    }
                }
            });

            activeAiCall.enqueue(new Callback() {
            public void onFailure(@NonNull Call call, @NonNull IOException e) {
                activeAiCall = null;
                releaseAiWakeLock();
                boolean isCancel = call.isCanceled()
                        || (e instanceof okhttp3.internal.http2.StreamResetException)
                        || (e.getMessage() != null && e.getMessage().contains("CANCEL"))
                        || (e.getCause() != null && e.getCause().getMessage() != null && e.getCause().getMessage().contains("CANCEL"));
                if (isCancel) {
                    // User-initiated cancel — silently reset state
                    mainHandler.post(() -> {
                        setAiGeneratingState(false, null);
                    });
                    return;
                }
                AppLogger.log(TAG, "AI API request failed", e);
                mainHandler.post(() -> {
                    setAiGeneratingState(false, null);
                    String baseErr = appContext != null
                            ? appContext.getString(R.string.gemini_error_api_failure)
                            : (isAdded() && getContext() != null ? getString(R.string.gemini_error_api_failure) : "API failure");
                    String errMsg = baseErr + " (" + e.getMessage() + ")";
                    if (isAdded() && isResumed() && getContext() != null) {
                        showAssistantError(errMsg, hasNextLlm);
                    } else {
                        pendingAiError = errMsg;
                        pendingAiErrorHasNext = hasNextLlm;
                    }
                });
            }

            @Override
            public void onResponse(@NonNull Call call, @NonNull Response response) throws IOException {
                try (Response r = response) {
                    if (r.isSuccessful() && r.body() != null) {
                        StringBuilder accumulatedText = new StringBuilder();
                        StringBuilder fallbackBuffer = new StringBuilder();
                        boolean isStreaming = false;

                        try (java.io.BufferedReader reader = new java.io.BufferedReader(
                                new java.io.InputStreamReader(r.body().byteStream(), "UTF-8"))) {
                            String line;
                            while ((line = reader.readLine()) != null) {
                                if (line.startsWith("data: ")) {
                                    isStreaming = true;
                                    String data = line.substring(6).trim();
                                    if (data.equals("[DONE]")) break;
                                    try {
                                        JSONObject chunk = new JSONObject(data);
                                        String token = "";
                                        if (chunk.has("choices")) {
                                            org.json.JSONArray choices = chunk.getJSONArray("choices");
                                            if (choices.length() > 0) {
                                                JSONObject choice0 = choices.getJSONObject(0);
                                                JSONObject delta = choice0.optJSONObject("delta");
                                                if (delta != null && !delta.isNull("content")) {
                                                    token = delta.optString("content", "");
                                                }
                                                // llama.cpp text field fallback
                                                if ((token.isEmpty() || "null".equals(token)) && !choice0.isNull("text")) {
                                                    token = choice0.optString("text", "");
                                                }
                                            }
                                        }
                                        if ("null".equals(token)) {
                                            token = "";
                                        }
                                        if (!token.isEmpty()) {
                                            accumulatedText.append(token);
                                            final String preview = accumulatedText.toString();
                                            currentStreamingPreview = preview;
                                            mainHandler.post(() -> {
                                                if (!isAdded() || assistantSheetView == null) return;
                                                TextView txtPreview = assistantSheetView
                                                        .findViewById(R.id.txt_assistant_streaming_preview);
                                                if (txtPreview != null) {
                                                    txtPreview.setVisibility(View.VISIBLE);
                                                    txtPreview.setText(preview);
                                                }
                                            });
                                        }
                                    } catch (Exception ignored) {}
                                } else if (!line.isEmpty()) {
                                    fallbackBuffer.append(line);
                                }
                            }
                        }

                        // Non-streaming fallback: server ignored stream:true and returned plain JSON
                        if (!isStreaming && fallbackBuffer.length() > 0) {
                            try {
                                JSONObject root = new JSONObject(fallbackBuffer.toString());
                                if (root.has("choices")) {
                                    accumulatedText.append(
                                            root.getJSONArray("choices")
                                                    .getJSONObject(0)
                                                    .getJSONObject("message")
                                                    .getString("content"));
                                } else if (root.has("candidates")) {
                                    accumulatedText.append(
                                            root.getJSONArray("candidates")
                                                    .getJSONObject(0)
                                                    .getJSONObject("content")
                                                    .getJSONArray("parts")
                                                    .getJSONObject(0)
                                                    .getString("text"));
                                }
                            } catch (Exception e) {
                                AppLogger.log(TAG, "Error parsing non-streaming AI response", e);
                            }
                        }

                        String processedAiText = accumulatedText.toString().trim();
                        if (processedAiText.startsWith("null")) {
                            processedAiText = processedAiText.substring(4).trim();
                        }
                        final String finalAiText = processedAiText;
                        activeAiCall = null;
                        String[] options = parseAiOptions(finalAiText);
                        String[] rawOptions = (options != null && options.length > 0) ? options : new String[]{finalAiText};

                        if (appContext != null && !finalAiText.isEmpty()) {
                            AppPrefs bgPrefsCheck = AppPrefs.getInstance(appContext);
                            boolean nanoEnabled = bgPrefsCheck.getBoolean(ApiConstants.KEY_AI_NANO_REWRITE_ENABLED, false);
                            Boolean nanoSupported = GeminiNanoRewriterHelper.getCachedSupportedState();
                            if (nanoEnabled && !Boolean.FALSE.equals(nanoSupported)) {
                                String nanoTone = bgPrefsCheck.getString(
                                        ApiConstants.KEY_AI_NANO_DEFAULT_TONE,
                                        GeminiNanoRewriterHelper.TONE_REPHRASE);
                                if (selectedAiTone == AiTone.FORMAL) {
                                    nanoTone = GeminiNanoRewriterHelper.TONE_PROFESSIONAL;
                                } else if (selectedAiTone == AiTone.SHORTEN) {
                                    nanoTone = GeminiNanoRewriterHelper.TONE_SHORTEN;
                                } else if (selectedAiTone == AiTone.LONGER) {
                                    nanoTone = GeminiNanoRewriterHelper.TONE_ELABORATE;
                                }
                                final String nanoStatusMsg = appContext.getString(R.string.nano_rewriting_status);
                                currentGeneratingStatus = nanoStatusMsg;
                                mainHandler.post(() -> {
                                    if (assistantSheetView != null) {
                                        TextView txtStatus = assistantSheetView.findViewById(R.id.txt_assistant_loading_status);
                                        if (txtStatus != null) {
                                            txtStatus.setText(nanoStatusMsg);
                                        }
                                    }
                                });
                                rawOptions = GeminiNanoRewriterHelper.rewriteOptionsBlocking(appContext, rawOptions, nanoTone);
                            }
                        }
                        final String[] finalOptions = rawOptions;

                        // Persist to AppPrefs immediately using application context so it is never lost
                        if (appContext != null && savedPrefsKey != null && !finalAiText.isEmpty()) {
                            try {
                                AppPrefs bgPrefs = AppPrefs.getInstance(appContext);
                                String existingJson = bgPrefs.getString(savedPrefsKey, "[]");
                                JSONArray bgArr = new JSONArray(existingJson);
                                List<String> bgList = new ArrayList<>();
                                for (int idx = 0; idx < bgArr.length(); idx++) {
                                    bgList.add(bgArr.getString(idx));
                                }
                                for (String opt : finalOptions) {
                                    String trimmed = opt.trim();
                                    if (!trimmed.isEmpty() && !bgList.contains(trimmed)) {
                                        bgList.add(trimmed);
                                    }
                                }
                                JSONArray newBgArr = new JSONArray();
                                for (String s : bgList) {
                                    newBgArr.put(s);
                                }
                                bgPrefs.putString(savedPrefsKey, newBgArr.toString());
                            } catch (Exception e) {
                                AppLogger.log(TAG, "Error persisting AI suggestions in background", e);
                            }
                        }

                        mainHandler.post(() -> {
                            setAiGeneratingState(false, null);
                            if (finalAiText.isEmpty()) {
                                String blockedErr = appContext != null
                                        ? appContext.getString(R.string.gemini_error_blocked)
                                        : (isAdded() && getContext() != null ? getString(R.string.gemini_error_blocked) : "Blocked");
                                if (isAdded() && isResumed() && getContext() != null) {
                                    showAssistantError(blockedErr, hasNextLlm);
                                } else {
                                    pendingAiError = blockedErr;
                                    pendingAiErrorHasNext = hasNextLlm;
                                }
                                return;
                            }
                            if (isAdded() && isResumed() && getContext() != null) {
                                onAiOptionsReceived(finalOptions);
                            } else {
                                pendingAiOptions = finalOptions;
                            }
                        });

                    } else {
                        String errorBody = r.body() != null ? r.body().string() : "";
                        AppLogger.log(TAG, "AI API returned error code: " + r.code() + ", body: " + errorBody);

                        String parsedErrorMsg = "";
                        try {
                            String errorBodyTrimmed = errorBody.trim();
                            if (errorBodyTrimmed.startsWith("[")) {
                                org.json.JSONArray arr = new org.json.JSONArray(errorBodyTrimmed);
                                if (arr.length() > 0) {
                                    org.json.JSONObject first = arr.getJSONObject(0);
                                    if (first.has("error")) {
                                        org.json.JSONObject inner = first.optJSONObject("error");
                                        if (inner != null) parsedErrorMsg = inner.optString("message", "");
                                    }
                                }
                            } else if (errorBodyTrimmed.startsWith("{")) {
                                org.json.JSONObject obj = new org.json.JSONObject(errorBodyTrimmed);
                                if (obj.has("error")) {
                                    org.json.JSONObject inner = obj.optJSONObject("error");
                                    if (inner != null) {
                                        parsedErrorMsg = inner.optString("message", "");
                                    } else {
                                        parsedErrorMsg = obj.optString("error", "");
                                    }
                                } else if (obj.has("message")) {
                                    parsedErrorMsg = obj.optString("message", "");
                                }
                            }
                        } catch (Exception ignored) {}

                        String finalError = (appContext != null
                                ? appContext.getString(R.string.gemini_error_api_error)
                                : "API Error") + " (Code: " + r.code() + ")";
                        if (!parsedErrorMsg.isEmpty()) {
                            finalError += "\n" + parsedErrorMsg;
                        }

                        final String errorMsgToDisplay = finalError;
                        activeAiCall = null;
                        mainHandler.post(() -> {
                            setAiGeneratingState(false, null);
                            if (isAdded() && isResumed() && getContext() != null) {
                                showAssistantError(errorMsgToDisplay, hasNextLlm);
                            } else {
                                pendingAiError = errorMsgToDisplay;
                                pendingAiErrorHasNext = hasNextLlm;
                            }
                        });
                    }
                } catch (Exception e) {
                    activeAiCall = null;
                    boolean isCancel = call.isCanceled()
                            || (e instanceof okhttp3.internal.http2.StreamResetException)
                            || (e.getMessage() != null && e.getMessage().contains("CANCEL"))
                            || (e.getCause() != null && e.getCause().getMessage() != null && e.getCause().getMessage().contains("CANCEL"));
                    if (isCancel) {
                        mainHandler.post(() -> {
                            setAiGeneratingState(false, null);
                        });
                        return;
                    }
                    AppLogger.log(TAG, "Exception during Gemini request", e);
                    mainHandler.post(() -> {
                        setAiGeneratingState(false, null);
                        String excErr = appContext != null
                                ? appContext.getString(R.string.gemini_error_exception)
                                : (isAdded() && getContext() != null ? getString(R.string.gemini_error_exception) : "Exception");
                        if (isAdded() && isResumed() && getContext() != null) {
                            showAssistantError(excErr, hasNextLlm);
                        } else {
                            pendingAiError = excErr;
                            pendingAiErrorHasNext = hasNextLlm;
                        }
                    });
                } finally {
                    releaseAiWakeLock();
                }
            }
        });
        }).start();
    }

    private void appendOrSetEditMessage(String newText) {
        if (newText == null) return;
        newText = newText.trim();
        if (newText.isEmpty()) return;

        CharSequence existingText = editMessage.getText();
        if (existingText != null && existingText.length() > 0) {
            String current = existingText.toString().trim();
            if (!current.isEmpty()) {
                // If it ends with punctuation, append with a space, else add punctuation or a space
                editMessage.setText(current + " " + newText);
            } else {
                editMessage.setText(newText);
            }
        } else {
            editMessage.setText(newText);
        }
        editMessage.setSelection(editMessage.getText().length());
    }

    private String[] parseAiOptions(String text) {
        if (text == null || text.trim().isEmpty()) return new String[0];
        
        // 1. Try our explicit delimiter
        if (text.contains("|||")) {
            return text.split("\\|\\|\\|");
        }
        
        // 2. Try falling back to markdown list items (* or -) or numbered lists (1. 2.)
        String[] lines = text.split("\n");
        java.util.List<String> options = new java.util.ArrayList<>();
        StringBuilder currentOpt = new StringBuilder();
        
        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) continue;
            
            // If line starts with a list marker, treat it as a new option
            if (trimmed.matches("^(?:\\d+\\.|[-*])\\s+.*")) {
                if (currentOpt.length() > 0) {
                    options.add(currentOpt.toString().trim());
                    currentOpt.setLength(0);
                }
                // Strip the marker
                currentOpt.append(trimmed.replaceFirst("^(?:\\d+\\.|[-*])\\s+", "")).append("\n");
            } else {
                currentOpt.append(trimmed).append("\n");
            }
        }
        if (currentOpt.length() > 0) {
            options.add(currentOpt.toString().trim());
        }
        
        // If we found multiple options via fallback, return them
        if (options.size() > 1) {
            return options.toArray(new String[0]);
        }
        
        // 3. Fallback: just return the whole text as 1 option or try splitting by double newline
        String[] doubleNewlines = text.split("\n\\s*\n");
        if (doubleNewlines.length > 1) {
            return doubleNewlines;
        }
        
        return new String[]{text.trim()};
    }

    private void showAssistantBottomSheet() {
        if (!isFragmentSafe() || getActivity() == null || getActivity().isFinishing() || getActivity().isDestroyed()) return;
        if (assistantDialog != null && assistantDialog.isShowing()) {
            BottomSheetUtils.expand(assistantDialog);
            if (isAiGenerating) {
                setAiGeneratingState(true, currentGeneratingStatus);
            }
            return;
        }
        if (assistantDialog != null) {
            try { assistantDialog.dismiss(); } catch (Exception ignored) {}
        }
        assistantDialog = new BottomSheetDialog(context());
        BottomSheetUtils.setupFullHeight(assistantDialog);

        assistantSheetView = getLayoutInflater().inflate(R.layout.bottom_sheet_conversation_assistant, null);

        TextView txtTitle = assistantSheetView.findViewById(R.id.txt_assistant_title);
        TextView txtSubtitle = assistantSheetView.findViewById(R.id.txt_assistant_subtitle);
        View layoutAiSection = assistantSheetView.findViewById(R.id.layout_ai_section);
        ChipGroup chipGroupModels = assistantSheetView.findViewById(R.id.chip_group_ai_models);
        MaterialButton btnActionIntro = assistantSheetView.findViewById(R.id.btn_action_intro);
        MaterialButton btnGetMore = assistantSheetView.findViewById(R.id.btn_get_more_answers);
        LinearLayout layoutSuggestionsContainer = assistantSheetView.findViewById(R.id.layout_ai_suggestions_container);
        LinearLayout layoutSuggestionsList = assistantSheetView.findViewById(R.id.layout_ai_suggestions_list);
        LinearLayout layoutQuickResponsesList = assistantSheetView.findViewById(R.id.layout_quick_responses_list);
        TextView txtEmptyQuickResponses = assistantSheetView.findViewById(R.id.txt_empty_quick_responses);

        boolean isReplyMode = (targetedReplyItem != null);
        String partnerName = (otherName != null && !otherName.isEmpty()) ? otherName : "";

        if (txtSubtitle != null) {
            if (isReplyMode && targetedReplyItem.text != null && !targetedReplyItem.text.isEmpty()) {
                String snippet = targetedReplyItem.text.trim().replace("\n", " ");
                if (snippet.length() > 35) {
                    snippet = snippet.substring(0, 32) + "...";
                }
                txtSubtitle.setText(getString(R.string.assistant_reply_subtitle, snippet));
                txtSubtitle.setVisibility(View.VISIBLE);
            } else if (!partnerName.isEmpty()) {
                txtSubtitle.setText(getString(R.string.assistant_dialog_subtitle, partnerName));
                txtSubtitle.setVisibility(View.VISIBLE);
            } else {
                txtSubtitle.setVisibility(View.GONE);
            }
        }

        AppPrefs prefs = AppPrefs.getInstance(context());
        boolean isAiUnlocked = prefs.getBoolean(ApiConstants.KEY_AI_UNLOCKED, false);

        if (!isAiUnlocked) {
            if (layoutAiSection != null) layoutAiSection.setVisibility(View.GONE);
            if (txtTitle != null) txtTitle.setText(R.string.quick_responses_title);
        } else {
            if (layoutAiSection != null) layoutAiSection.setVisibility(View.VISIBLE);
            if (txtTitle != null) txtTitle.setText(R.string.assistant_panel_title);

            if (chipGroupModels != null) {
                chipGroupModels.removeAllViews();
                String[] slotNames = getAiSlotNames();
                for (int i = 0; i < slotNames.length; i++) {
                    Chip chip = new Chip(context());
                    chip.setText(slotNames[i]);
                    chip.setCheckable(true);
                    chip.setId(View.generateViewId());
                    final int slotIndex = i;
                    chip.setOnClickListener(v -> currentLlmIndex = slotIndex);
                    chipGroupModels.addView(chip);
                    if (i == currentLlmIndex) {
                        chipGroupModels.check(chip.getId());
                    }
                }
                chipGroupModels.setOnCheckedStateChangeListener((group, checkedIds) -> {
                    if (checkedIds != null && !checkedIds.isEmpty()) {
                        int checkedId = checkedIds.get(0);
                        for (int i = 0; i < group.getChildCount(); i++) {
                            if (group.getChildAt(i).getId() == checkedId) {
                                currentLlmIndex = i;
                                break;
                            }
                        }
                    }
                });
            }

            ChipGroup chipGroupTone = assistantSheetView.findViewById(R.id.chip_group_ai_tone);
            com.google.android.material.textfield.TextInputLayout layoutCustomSteer = assistantSheetView.findViewById(R.id.layout_custom_steer);
            com.google.android.material.textfield.TextInputEditText editCustomSteer = assistantSheetView.findViewById(R.id.edit_custom_steer);
            MaterialButton btnActionRefineDraft = assistantSheetView.findViewById(R.id.btn_action_refine_draft);

            if (editCustomSteer != null && !customAiToneText.isEmpty()) {
                editCustomSteer.setText(customAiToneText);
            }

            if (chipGroupTone != null) {
                int chipIdToCheck = R.id.chip_tone_default;
                if (selectedAiTone == AiTone.FORMAL) chipIdToCheck = R.id.chip_tone_formal;
                else if (selectedAiTone == AiTone.SHORTEN) chipIdToCheck = R.id.chip_tone_shorten;
                else if (selectedAiTone == AiTone.LONGER) chipIdToCheck = R.id.chip_tone_longer;
                else if (selectedAiTone == AiTone.CUSTOM) chipIdToCheck = R.id.chip_tone_custom;
                chipGroupTone.check(chipIdToCheck);

                if (layoutCustomSteer != null) {
                    layoutCustomSteer.setVisibility(selectedAiTone == AiTone.CUSTOM ? View.VISIBLE : View.GONE);
                }

                chipGroupTone.setOnCheckedStateChangeListener((group, checkedIds) -> {
                    if (checkedIds != null && !checkedIds.isEmpty()) {
                        int checkedId = checkedIds.get(0);
                        if (checkedId == R.id.chip_tone_formal) {
                            selectedAiTone = AiTone.FORMAL;
                        } else if (checkedId == R.id.chip_tone_shorten) {
                            selectedAiTone = AiTone.SHORTEN;
                        } else if (checkedId == R.id.chip_tone_longer) {
                            selectedAiTone = AiTone.LONGER;
                        } else if (checkedId == R.id.chip_tone_custom) {
                            selectedAiTone = AiTone.CUSTOM;
                        } else {
                            selectedAiTone = AiTone.DEFAULT;
                        }
                    } else {
                        selectedAiTone = AiTone.DEFAULT;
                    }
                    if (layoutCustomSteer != null) {
                        layoutCustomSteer.setVisibility(selectedAiTone == AiTone.CUSTOM ? View.VISIBLE : View.GONE);
                    }
                });
            }

            String currentDraft = (editMessage != null && editMessage.getText() != null)
                    ? editMessage.getText().toString().trim() : "";
            if (btnActionRefineDraft != null) {
                if (!currentDraft.isEmpty()) {
                    btnActionRefineDraft.setVisibility(View.VISIBLE);
                    btnActionRefineDraft.setOnClickListener(v -> {
                        if (editCustomSteer != null && editCustomSteer.getText() != null) {
                            customAiToneText = editCustomSteer.getText().toString().trim();
                        }
                        triggerAssistantAiRefineDraft(currentDraft);
                    });
                } else {
                    btnActionRefineDraft.setVisibility(View.GONE);
                }
            }

            if (btnActionIntro != null) {
                if (isReplyMode) {
                    btnActionIntro.setText(R.string.assistant_generate_reply);
                    btnActionIntro.setOnClickListener(v -> {
                        if (editCustomSteer != null && editCustomSteer.getText() != null) {
                            customAiToneText = editCustomSteer.getText().toString().trim();
                        }
                        triggerAssistantAiReply(targetedReplyItem);
                    });
                } else {
                    btnActionIntro.setText(R.string.assistant_generate_intro);
                    btnActionIntro.setOnClickListener(v -> {
                        if (editCustomSteer != null && editCustomSteer.getText() != null) {
                            customAiToneText = editCustomSteer.getText().toString().trim();
                        }
                        triggerAssistantAiIntro();
                    });
                }
            }

            if (accumulatedAiSuggestions.isEmpty()) {
                loadSavedAiSuggestions();
            }
            renderAccumulatedSuggestions(layoutSuggestionsContainer, layoutSuggestionsList, btnGetMore);

            View btnClearSuggestions = assistantSheetView.findViewById(R.id.btn_clear_ai_suggestions);
            if (btnClearSuggestions != null) {
                btnClearSuggestions.setOnClickListener(v -> clearSavedAiSuggestions());
            }

            if (btnGetMore != null) {
                btnGetMore.setOnClickListener(v -> {
                    if (editCustomSteer != null && editCustomSteer.getText() != null) {
                        customAiToneText = editCustomSteer.getText().toString().trim();
                    }
                    if (lastDraftToRefine != null && !lastDraftToRefine.isEmpty()) {
                        triggerAssistantAiRefineDraft(lastDraftToRefine);
                    } else if (targetedReplyItem != null) {
                        triggerAssistantAiReply(targetedReplyItem);
                    } else if (lastSpecificMessage != null && !lastSpecificMessage.isEmpty()) {
                        setAiGeneratingState(true, randomLoadingMessage(R.array.gemini_status_targeted));
                        callGeminiApi(lastMyProfile, lastOtherProfile, lastHistory, lastSpecificMessage);
                    } else {
                        triggerAssistantAiIntro();
                    }
                });
            }
        }

        populateQuickResponses(layoutQuickResponsesList, txtEmptyQuickResponses);

        assistantDialog.setOnDismissListener(dialog -> {
            targetedReplyItem = null;
        });
        assistantDialog.setContentView(assistantSheetView);
        try { assistantDialog.show(); } catch (Exception ignored) {}
        if (isAiGenerating) {
            setAiGeneratingState(true, currentGeneratingStatus);
        }
    }

    private void triggerAssistantAiIntro() {
        AppPrefs prefs = AppPrefs.getInstance(context());
        String savedToken = prefs.getString(ApiConstants.KEY_AI_TOKEN, "").trim();
        if (savedToken.isEmpty() && ApiConstants.GEMINI_API_KEY.isEmpty()) {
            Toast.makeText(context(), R.string.gemini_error_no_token, Toast.LENGTH_LONG).show();
            startActivity(new Intent(context(), SettingsIntelligenceActivity.class));
            return;
        }
        lastDraftToRefine = null;
        setAiGeneratingState(true, randomLoadingMessage(R.array.gemini_status_intros));
        onGeminiGenerate(false);
    }

    private void triggerAssistantAiReply(MessageAdapter.MessageItem item) {
        if (item == null) return;
        AppPrefs prefs = AppPrefs.getInstance(context());
        String savedToken = prefs.getString(ApiConstants.KEY_AI_TOKEN, "").trim();
        if (savedToken.isEmpty() && ApiConstants.GEMINI_API_KEY.isEmpty()) {
            Toast.makeText(context(), R.string.gemini_error_no_token, Toast.LENGTH_LONG).show();
            startActivity(new Intent(context(), SettingsIntelligenceActivity.class));
            return;
        }
        lastDraftToRefine = null;
        onGeminiGenerateSpecific(item);
    }

    private void triggerAssistantAiRefineDraft(String draft) {
        if (draft == null || draft.trim().isEmpty()) return;
        AppPrefs prefs = AppPrefs.getInstance(context());
        String savedToken = prefs.getString(ApiConstants.KEY_AI_TOKEN, "").trim();
        if (savedToken.isEmpty() && ApiConstants.GEMINI_API_KEY.isEmpty()) {
            Toast.makeText(context(), R.string.gemini_error_no_token, Toast.LENGTH_LONG).show();
            startActivity(new Intent(context(), SettingsIntelligenceActivity.class));
            return;
        }
        lastDraftToRefine = draft;
        setAiGeneratingState(true, randomLoadingMessage(R.array.gemini_status_replies));
        onGeminiGenerate(false);
    }

    private void showAssistantError(String errMsg, boolean hasNextLlm) {
        if (!isFragmentSafe() || getActivity() == null || getActivity().isFinishing() || getActivity().isDestroyed()) return;
        if (assistantDialog == null || !assistantDialog.isShowing()) {
            showAssistantBottomSheet();
        } else {
            BottomSheetUtils.expand(assistantDialog);
        }
        if (assistantSheetView != null) {
            View loadingLayout = assistantSheetView.findViewById(R.id.layout_assistant_loading);
            View errorLayout = assistantSheetView.findViewById(R.id.layout_assistant_error);
            TextView txtError = assistantSheetView.findViewById(R.id.txt_assistant_error_message);
            View btnRetry = assistantSheetView.findViewById(R.id.btn_assistant_retry);

            if (loadingLayout != null) loadingLayout.setVisibility(View.GONE);
            if (errorLayout != null) errorLayout.setVisibility(View.VISIBLE);
            if (txtError != null) txtError.setText(errMsg);
            if (btnRetry != null) {
                btnRetry.setOnClickListener(v -> {
                    errorLayout.setVisibility(View.GONE);
                    if (lastDraftToRefine != null && !lastDraftToRefine.isEmpty()) {
                        triggerAssistantAiRefineDraft(lastDraftToRefine);
                    } else {
                        String status = randomLoadingMessage(R.array.gemini_status_intros);
                        if (lastSpecificMessage != null && !lastSpecificMessage.isEmpty()) {
                            status = randomLoadingMessage(R.array.gemini_status_targeted);
                        } else if (lastHistory != null && !lastHistory.trim().isEmpty()) {
                            status = randomLoadingMessage(R.array.gemini_status_replies);
                        }
                        setAiGeneratingState(true, status);
                        callGeminiApi(lastMyProfile, lastOtherProfile, lastHistory, lastSpecificMessage);
                    }
                });
            }
        }
    }

    private void onAiOptionsReceived(String[] options) {
        if (!isFragmentSafe() || getActivity() == null || getActivity().isFinishing() || getActivity().isDestroyed()) return;
        if (options == null || options.length == 0) return;
        for (String opt : options) {
            String trimmed = opt.trim();
            if (!trimmed.isEmpty() && !accumulatedAiSuggestions.contains(trimmed)) {
                accumulatedAiSuggestions.add(trimmed);
            }
        }
        saveAiSuggestions();

        if (assistantDialog == null || !assistantDialog.isShowing()) {
            showAssistantBottomSheet();
        } else {
            BottomSheetUtils.expand(assistantDialog);
            if (assistantSheetView != null) {
                LinearLayout container = assistantSheetView.findViewById(R.id.layout_ai_suggestions_container);
                LinearLayout list = assistantSheetView.findViewById(R.id.layout_ai_suggestions_list);
                MaterialButton btnMore = assistantSheetView.findViewById(R.id.btn_get_more_answers);
                renderAccumulatedSuggestions(container, list, btnMore);

                View scrollView = assistantSheetView;
                if (scrollView instanceof androidx.core.widget.NestedScrollView && list != null) {
                    scrollView.post(() -> ((androidx.core.widget.NestedScrollView) scrollView).smoothScrollTo(0, list.getBottom()));
                }
            }
        }
    }

    private String getAiSuggestionsPrefsKey() {
        if (otherUserId != null && !otherUserId.isEmpty()) {
            return "ai_saved_suggestions_" + otherUserId;
        } else if (conversationLink != null && !conversationLink.isEmpty()) {
            return "ai_saved_suggestions_" + conversationLink;
        }
        return null;
    }

    private synchronized void loadSavedAiSuggestions() {
        String key = getAiSuggestionsPrefsKey();
        if (key == null) return;
        Context ctx = context();
        if (ctx == null) return;
        AppPrefs prefs = AppPrefs.getInstance(ctx);
        String json = prefs.getString(key, "[]");
        try {
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length(); i++) {
                String s = arr.getString(i).trim();
                if (!s.isEmpty() && !accumulatedAiSuggestions.contains(s)) {
                    accumulatedAiSuggestions.add(s);
                }
            }
        } catch (Exception e) {
            AppLogger.log(TAG, "Error loading saved AI suggestions", e);
        }
    }

    private synchronized void saveAiSuggestions() {
        String key = getAiSuggestionsPrefsKey();
        if (key == null) return;
        Context ctx = context();
        if (ctx == null) return;
        AppPrefs prefs = AppPrefs.getInstance(ctx);
        JSONArray arr = new JSONArray();
        for (String s : accumulatedAiSuggestions) {
            arr.put(s);
        }
        prefs.putString(key, arr.toString());
    }

    private synchronized void clearSavedAiSuggestions() {
        accumulatedAiSuggestions.clear();
        String key = getAiSuggestionsPrefsKey();
        if (key != null) {
            Context ctx = context();
            if (ctx != null) {
                AppPrefs.getInstance(ctx).remove(key);
            }
        }
        if (assistantSheetView != null) {
            LinearLayout container = assistantSheetView.findViewById(R.id.layout_ai_suggestions_container);
            LinearLayout list = assistantSheetView.findViewById(R.id.layout_ai_suggestions_list);
            MaterialButton btnMore = assistantSheetView.findViewById(R.id.btn_get_more_answers);
            renderAccumulatedSuggestions(container, list, btnMore);
        }
    }

    private void renderAccumulatedSuggestions(View container, LinearLayout list, View btnMore) {
        if (container == null || list == null) return;
        if (accumulatedAiSuggestions.isEmpty()) {
            container.setVisibility(View.GONE);
            if (btnMore != null) btnMore.setVisibility(View.GONE);
            return;
        }
        container.setVisibility(View.VISIBLE);
        if (btnMore != null) btnMore.setVisibility(View.VISIBLE);
        list.removeAllViews();
        for (String suggestion : accumulatedAiSuggestions) {
            addSuggestionCard(list, null, suggestion);
        }
    }

    private void addSuggestionCard(LinearLayout parent, String badgeText, String messageText) {
        if (parent == null || getContext() == null) return;
        View cardView = getLayoutInflater().inflate(R.layout.item_assistant_card, parent, false);
        TextView txtBadge = cardView.findViewById(R.id.item_card_badge);
        TextView txtMessage = cardView.findViewById(R.id.item_card_text);
        MaterialButton btnNanoTone = cardView.findViewById(R.id.btn_card_nano_tone);

        if (badgeText != null && !badgeText.isEmpty()) {
            txtBadge.setText(badgeText);
            txtBadge.setVisibility(View.VISIBLE);
        } else {
            txtBadge.setVisibility(View.GONE);
        }

        txtMessage.setText(messageText);

        if (btnNanoTone != null) {
            Boolean cachedSupport = GeminiNanoRewriterHelper.getCachedSupportedState();
            if (Boolean.TRUE.equals(cachedSupport)) {
                btnNanoTone.setVisibility(View.VISIBLE);
                btnNanoTone.setOnClickListener(v -> showNanoTonePopupForCard(btnNanoTone, txtBadge, txtMessage));
            } else if (Boolean.FALSE.equals(cachedSupport)) {
                btnNanoTone.setVisibility(View.GONE);
            } else {
                btnNanoTone.setVisibility(View.GONE);
                GeminiNanoRewriterHelper.checkIfSupported(requireContext(), (isSupported, status) -> {
                    if (!isAdded() || getContext() == null) return;
                    if (isSupported) {
                        btnNanoTone.setVisibility(View.VISIBLE);
                        btnNanoTone.setOnClickListener(v -> showNanoTonePopupForCard(btnNanoTone, txtBadge, txtMessage));
                    } else {
                        btnNanoTone.setVisibility(View.GONE);
                    }
                });
            }
        }

        cardView.setOnClickListener(v -> {
            String currentCardText = txtMessage.getText() != null ? txtMessage.getText().toString() : messageText;
            if (assistantDialog != null && assistantDialog.isShowing()) {
                assistantDialog.dismiss();
            }
            if (lastDraftToRefine != null && !lastDraftToRefine.isEmpty() && editMessage != null) {
                editMessage.setText(currentCardText);
                lastDraftToRefine = null;
            } else {
                appendOrSetEditMessage(currentCardText);
            }
            if (editMessage != null) {
                editMessage.requestFocus();
                if (editMessage.getText() != null) {
                    editMessage.setSelection(editMessage.getText().length());
                }
            }
        });

        parent.addView(cardView);
    }

    private void showNanoTonePopupForCard(MaterialButton anchorBtn, TextView txtBadge, TextView txtMessage) {
        if (getContext() == null || txtMessage == null) return;
        android.widget.PopupMenu popup = new android.widget.PopupMenu(requireContext(), anchorBtn);
        final String[] toneKeys = new String[] {
            GeminiNanoRewriterHelper.TONE_REPHRASE,
            GeminiNanoRewriterHelper.TONE_FRIENDLY,
            GeminiNanoRewriterHelper.TONE_EMOJIFY,
            GeminiNanoRewriterHelper.TONE_SHORTEN,
            GeminiNanoRewriterHelper.TONE_ELABORATE,
            GeminiNanoRewriterHelper.TONE_PROFESSIONAL
        };
        final String[] toneLabels = new String[] {
            getString(R.string.nano_tone_rephrase),
            getString(R.string.nano_tone_friendly),
            getString(R.string.nano_tone_emojify),
            getString(R.string.nano_tone_shorten),
            getString(R.string.nano_tone_elaborate),
            getString(R.string.nano_tone_professional)
        };
        for (int i = 0; i < toneLabels.length; i++) {
            popup.getMenu().add(0, i, i, "✨ " + toneLabels[i]);
        }
        popup.setOnMenuItemClickListener(item -> {
            int idx = item.getItemId();
            if (idx < 0 || idx >= toneKeys.length) return false;
            String selectedToneKey = toneKeys[idx];
            String selectedToneLabel = toneLabels[idx];
            String originalText = txtMessage.getText() != null ? txtMessage.getText().toString().trim() : "";
            if (originalText.isEmpty()) return true;

            anchorBtn.setEnabled(false);
            anchorBtn.setAlpha(0.4f);
            if (txtBadge != null) {
                txtBadge.setText(R.string.nano_rewriting_card);
                txtBadge.setVisibility(View.VISIBLE);
            }

            GeminiNanoRewriterHelper.rewriteSingleAsync(requireContext(), originalText, selectedToneKey,
                    new GeminiNanoRewriterHelper.RewriteSingleCallback() {
                        @Override
                        public void onSuccess(@NonNull String rewrittenText, @NonNull List<String> allVariants) {
                            if (!isAdded() || getContext() == null) return;
                            anchorBtn.setEnabled(true);
                            anchorBtn.setAlpha(1.0f);
                            txtMessage.setText(rewrittenText);
                            if (txtBadge != null) {
                                txtBadge.setText("✨ Nano · " + selectedToneLabel);
                                txtBadge.setVisibility(View.VISIBLE);
                            }
                            synchronized (ConversationFragment.this) {
                                int pos = accumulatedAiSuggestions.indexOf(originalText);
                                if (pos >= 0) {
                                    accumulatedAiSuggestions.set(pos, rewrittenText);
                                } else if (!accumulatedAiSuggestions.contains(rewrittenText)) {
                                    accumulatedAiSuggestions.add(rewrittenText);
                                }
                                saveAiSuggestions();
                            }
                        }

                        @Override
                        public void onError(@NonNull String errorMessage) {
                            if (!isAdded() || getContext() == null) return;
                            anchorBtn.setEnabled(true);
                            anchorBtn.setAlpha(1.0f);
                            if (txtBadge != null) {
                                txtBadge.setVisibility(View.GONE);
                            }
                            Toast.makeText(
                                    requireContext(),
                                    getString(R.string.nano_rewrite_failed, errorMessage),
                                    Toast.LENGTH_SHORT
                            ).show();
                        }
                    });
            return true;
        });
        popup.show();
    }

    private void populateQuickResponses(LinearLayout layoutList, TextView txtEmpty) {
        if (layoutList == null || getContext() == null) return;
        layoutList.removeAllViews();
        Context ctx = context();
        AppPrefs prefs = AppPrefs.getInstance(ctx);
        String myId = prefs.getString(ApiConstants.KEY_USER_ID, "");
        String key = ApiConstants.KEY_QUICK_RESPONSES;
        if (!myId.isEmpty()) {
            key = ApiConstants.KEY_QUICK_RESPONSES + "_" + myId;
        }
        String json = prefs.getString(key, "[]");
        try {
            JSONArray arr = new JSONArray(json);
            if (arr.length() == 0) {
                if (txtEmpty != null) txtEmpty.setVisibility(View.VISIBLE);
                return;
            }
            if (txtEmpty != null) txtEmpty.setVisibility(View.GONE);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject obj = arr.getJSONObject(i);
                String label = obj.optString("label", "");
                String message = obj.optString("message", "");
                if (label.isEmpty() || message.isEmpty()) continue;

                String formattedMsg = message;
                if (otherName != null && !otherName.isEmpty()) {
                    formattedMsg = formattedMsg.replace("{name}", otherName);
                }

                addQuickResponseCard(layoutList, label, formattedMsg);
            }
        } catch (Exception e) {
            AppLogger.log(TAG, "Error populating quick responses", e);
            if (txtEmpty != null) txtEmpty.setVisibility(View.VISIBLE);
        }
    }

    private void addQuickResponseCard(LinearLayout parent, String label, String formattedMessage) {
        if (parent == null || getContext() == null) return;
        View cardView = getLayoutInflater().inflate(R.layout.item_assistant_card, parent, false);
        TextView txtBadge = cardView.findViewById(R.id.item_card_badge);
        TextView txtMessage = cardView.findViewById(R.id.item_card_text);

        txtBadge.setText(label);
        txtBadge.setVisibility(View.VISIBLE);
        txtMessage.setText(formattedMessage);

        cardView.setOnClickListener(v -> {
            if (assistantDialog != null && assistantDialog.isShowing()) {
                assistantDialog.dismiss();
            }
            if (editMessage != null) {
                editMessage.setText(formattedMessage);
                if (editMessage.getText() != null) {
                    editMessage.setSelection(editMessage.getText().length());
                }
                editMessage.requestFocus();
            }
        });

        parent.addView(cardView);
    }

    private String[] getAiSlotNames() {
        AppPrefs prefs = AppPrefs.getInstance(context());
        String savedConfigsJson = prefs.getString(ApiConstants.KEY_AI_CONFIGS, "[]");
        try {
            JSONArray configs = new JSONArray(savedConfigsJson);
            if (configs.length() == 0) return new String[]{"LLM 1"};
            String[] names = new String[configs.length()];
            for (int i = 0; i < configs.length(); i++) {
                JSONObject config = configs.getJSONObject(i);
                String fName = config.optString("friendlyName", "");
                if (fName.trim().isEmpty()) fName = "LLM " + (i + 1);
                names[i] = fName;
            }
            return names;
        } catch (Exception e) {
            return new String[]{"LLM 1"};
        }
    }



    private int dpToPx(int dp) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, dp, getResources().getDisplayMetrics()));
    }

    private void archiveConversation() {
        if (conversationLink == null || conversationLink.isEmpty())
            return;

        JSONObject payload = new JSONObject();
        try {
            payload.put("folder_link", "/rest/users/" + myUserId + "/conversations/archived");
        } catch (Exception e) {
            AppLogger.log(TAG, "Error putting folder_link in archiveConversation", e);
        }

        RequestBody body = RequestBody.create(payload.toString(),
                MediaType.parse("application/vnd.jalf.convo.conversationchange+json; charset=utf-8"));

        Request request = new Request.Builder()
                .url(getAbsoluteUrl(conversationLink))
                .post(body)
                .addHeader("Cookie", fullCookie)
                .addHeader("x-csrftoken", suid)
                .addHeader("User-Agent", ApiConstants.USER_AGENT)
                .build();

        client.newCall(request).enqueue(new Callback() {
            @Override
            public void onFailure(@NonNull Call call, @NonNull IOException e) {
                mainHandler.post(() -> {
                    if (!isFragmentSafe()) return;
                    Toast.makeText(context(), R.string.error_failed_to_archive, Toast.LENGTH_SHORT).show();
                });
            }

            @Override
            public void onResponse(@NonNull Call call, @NonNull Response response) throws IOException {
                try (Response r = response) {
                    if (r.isSuccessful()) {
                        mainHandler.post(() -> {
                            if (!isFragmentSafe()) return;
                            Toast.makeText(context(), R.string.status_archived, Toast.LENGTH_SHORT).show();
                            if (getActivity() instanceof ConversationActivity) {
                                getActivity().finish();
                            }
                        });
                    } else {
                        mainHandler.post(() -> {
                            if (!isFragmentSafe()) return;
                            Toast.makeText(context(), getString(R.string.error_archive_code), Toast.LENGTH_SHORT).show();
                        });
                    }
                }
            }
        });
    }

    private void deleteConversation() {
        if (conversationLink == null || conversationLink.isEmpty())
            return;

        Request request = new Request.Builder()
                .url(getAbsoluteUrl(conversationLink))
                .delete()
                .addHeader("Cookie", fullCookie)
                .addHeader("x-csrftoken", suid)
                .addHeader("User-Agent", ApiConstants.USER_AGENT)
                .build();

        client.newCall(request).enqueue(new Callback() {
            @Override
            public void onFailure(@NonNull Call call, @NonNull IOException e) {
                mainHandler.post(() -> {
                    if (!isFragmentSafe()) return;
                    Toast.makeText(context(), R.string.error_failed_to_delete, Toast.LENGTH_SHORT).show();
                });
            }

            @Override
            public void onResponse(@NonNull Call call, @NonNull Response response) throws IOException {
                try (Response r = response) {
                    if (r.isSuccessful()) {
                        mainHandler.post(() -> {
                            if (!isFragmentSafe()) return;
                            Toast.makeText(context(), R.string.status_deleted, Toast.LENGTH_SHORT).show();
                            if (getActivity() instanceof ConversationActivity) {
                                getActivity().finish();
                            }
                        });
                    } else {
                        mainHandler.post(() -> {
                            if (!isFragmentSafe()) return;
                            Toast.makeText(context(), getString(R.string.error_delete_code), Toast.LENGTH_SHORT).show();
                        });
                    }
                }
            }
        });
    }

    private void sendReadReceipt() {
        if (conversationLink == null || conversationLink.isEmpty())
            return;

        AppPrefs prefs = AppPrefs.getInstance(requireContext());
        boolean shouldSend = prefs.getBoolean(ApiConstants.KEY_SEND_READ_RECEIPTS, true);
        if (!shouldSend)
            return;

        JSONObject payload = new JSONObject();
        try {
            payload.put("read_until", "now");
        } catch (Exception e) {
            AppLogger.log("ConversationFragment", "Error putting read_until in sendReadReceipt", e);
        }

        RequestBody body = RequestBody.create(payload.toString(),
                MediaType.parse("application/vnd.jalf.convo.conversationchange+json; charset=utf-8"));

        Request request = new Request.Builder()
                .url(getAbsoluteUrl(conversationLink))
                .patch(body)
                .addHeader("Cookie", fullCookie)
                .addHeader("x-csrftoken", suid)
                .addHeader("User-Agent", ApiConstants.USER_AGENT)
                .addHeader("Accept", "*/*")
                .build();

        client.newCall(request).enqueue(new Callback() {
            @Override
            public void onFailure(@NonNull Call call, @NonNull IOException e) {
                AppLogger.log("ConversationFragment", "Failed to send read receipt", e);
            }

            @Override
            public void onResponse(@NonNull Call call, @NonNull Response response) throws IOException {
                try (Response r = response) {
                    AppLogger.log("ConversationFragment", "Read receipt status: " + r.code());
                }
            }
        });
    }

    private long lastTypingSentTime = 0;

    private void sendTypingIndicator() {
        if (conversationLink == null || conversationLink.isEmpty() || fullCookie == null || suid == null)
            return;

        Context ctx = getContext();
        if (ctx != null) {
            AppPrefs prefs = AppPrefs.getInstance(ctx);
            if (!prefs.getBoolean(ApiConstants.KEY_SEND_TYPING_INDICATOR, true)) {
                return;
            }
        }

        long now = System.currentTimeMillis();
        if (now - lastTypingSentTime < 10000L) {
            return;
        }
        lastTypingSentTime = now;

        RequestBody body = RequestBody.create("{\"is_typing\":1}",
                MediaType.parse("application/vnd.jalf.convo.typing+json; charset=utf-8"));

        Request request = new Request.Builder()
                .url(getAbsoluteUrl(conversationLink))
                .post(body)
                .addHeader("Cookie", fullCookie)
                .addHeader("x-csrftoken", suid)
                .addHeader("User-Agent", ApiConstants.USER_AGENT)
                .build();

        client.newCall(request).enqueue(new Callback() {
            @Override
            public void onFailure(@NonNull Call call, @NonNull IOException e) {
                AppLogger.log(TAG, "Failed to send typing indicator", e);
            }

            @Override
            public void onResponse(@NonNull Call call, @NonNull Response response) {
                response.close();
            }
        });
    }

    private String getAbsoluteUrl(String path) {
        if (path == null)
            return "";
        return path.startsWith("http") ? path : ApiConstants.BASE_URL + path;
    }

    private boolean isSameConversation(String link1, String link2) {
        return StringUtils.isSameConversation(link1, link2);
    }

    private void searchConversationLinkAndFetch(String targetUserId, int offset) {
        String[] endpoints = {
                "/rest/users/" + myUserId + "/conversations/active",
                "/rest/users/" + myUserId + "/conversations/new",
                "/rest/users/" + myUserId + "/conversations/archived",
                "/rest/users/" + myUserId + "/conversations/flirts"
        };
        searchConversationEndpoints(targetUserId, endpoints, 0, offset);
    }

    private void searchConversationEndpoints(String targetUserId, String[] endpoints, int endpointIndex, int offset) {
        if (endpointIndex >= endpoints.length) {
            mainHandler.post(() -> {
                if (!isFragmentSafe()) return;
                startNewConversation(targetUserId, null);
            });
            return;
        }

        int count = 50;
        Request request = new Request.Builder()
                .url(ApiConstants.BASE_URL + endpoints[endpointIndex] + "?offset=" + offset + "&count=" + count)
                .addHeader("Cookie", fullCookie)
                .addHeader("x-csrftoken", suid)
                .addHeader("User-Agent", ApiConstants.USER_AGENT)
                .build();

        client.newCall(request).enqueue(new Callback() {
            @Override
            public void onFailure(@NonNull Call call, @NonNull IOException e) {
                searchConversationEndpoints(targetUserId, endpoints, endpointIndex + 1, 0);
            }

            @Override
            public void onResponse(@NonNull Call call, @NonNull Response response) throws IOException {
                try (Response r = response) {
                    if (r.isSuccessful() && r.body() != null) {
                        try {
                            JSONObject json = new JSONObject(NetworkUtils.responseToString(r));
                            int total = json.optInt("total_conversations_count", -1);
                            JSONArray arr = json.optJSONArray("conversations");
                            if (arr != null) {
                                for (int i = 0; i < arr.length(); i++) {
                                    JSONObject obj = arr.getJSONObject(i);
                                    JSONArray members = obj.optJSONArray("other_members");
                                    if (members != null && members.length() > 0) {
                                        JSONObject m = members.getJSONObject(0);
                                        String uLink = m.optString("user_link", "");
                                        if (uLink.contains("/" + targetUserId)) {
                                            conversationLink = obj.optString("conversation_link", "");
                                            // Update MainActivity cache if we found it here
                                            if (getActivity() instanceof MainActivity) {
                                                getActivity()
                                                        .getSharedPreferences("ConversationLinks", Context.MODE_PRIVATE)
                                                        .edit().putString(targetUserId, conversationLink).apply();
                                            }
                                            mainHandler.post(() -> {
                                                if (!isFragmentSafe()) return;
                                                fetchMessages(null);
                                            });
                                            return;
                                        }
                                    }
                                }
                                // Try next page on same endpoint if not found
                                if (total > offset + count) {
                                    searchConversationEndpoints(targetUserId, endpoints, endpointIndex, offset + count);
                                    return;
                                }
                            }
                        } catch (Exception e) {
                            AppLogger.log(TAG, "Error parsing search endpoints JSON response", e);
                        }
                    }
                    // Not found in this endpoint (even after pages), move to next one
                    searchConversationEndpoints(targetUserId, endpoints, endpointIndex + 1, 0);
                }
            }
        });
    }

    private void startNewConversation(String userId, Runnable onSuccess) {
        if (userId == null || userId.isEmpty())
            return;

        JSONObject payload = new JSONObject();
        try {
            JSONArray members = new JSONArray();
            members.put("/rest/users/" + userId);
            payload.put("other_members", members);
        } catch (Exception e) {
            AppLogger.log(TAG, "Error building new conversation payload", e);
        }

        RequestBody body = RequestBody.create(payload.toString(),
                MediaType.parse("application/vnd.jalf.convo.newconversation+json"));

        Request request = new Request.Builder()
                .url(ApiConstants.BASE_URL + "/rest/users/" + myUserId + "/conversations/active")
                .post(body)
                .addHeader("Cookie", fullCookie)
                .addHeader("x-csrftoken", suid)
                .addHeader("User-Agent", ApiConstants.USER_AGENT)
                .build();

        client.newCall(request).enqueue(new Callback() {
            @Override
            public void onFailure(@NonNull Call call, @NonNull IOException e) {
                mainHandler.post(() -> {
                    if (!isFragmentSafe()) return;
                    Toast.makeText(context(), R.string.error_failed_to_start_convo, Toast.LENGTH_SHORT).show();
                });
            }

            @Override
            public void onResponse(@NonNull Call call, @NonNull Response response) throws IOException {
                try (Response r = response) {
                    if (r.isSuccessful()) {
                        String location = r.header("Location");
                        String bodyStr = NetworkUtils.responseToString(r);

                        if (location != null && !location.isEmpty()) {
                            conversationLink = location;
                        } else if (!bodyStr.isEmpty()) {
                            try {
                                if (bodyStr.startsWith("{")) {
                                    JSONObject json = new JSONObject(bodyStr);
                                    conversationLink = json.optString("conversation_link",
                                            json.optString("link", ""));
                                } else if (bodyStr.startsWith("/")) {
                                    conversationLink = bodyStr;
                                }
                            } catch (Exception ignored) {
                            }
                        }

                        if (conversationLink != null && !conversationLink.isEmpty()) {
                            mainHandler.post(() -> {
                                if (!isFragmentSafe()) return;
                                fetchMessages(null);
                                if (onSuccess != null) {
                                    onSuccess.run();
                                }
                            });
                        } else {
                            mainHandler.post(() -> {
                                if (!isFragmentSafe()) return;
                                Toast.makeText(context(), getString(R.string.error_starting_convo_code), Toast.LENGTH_SHORT)
                                    .show();
                                if (onSuccess != null) {
                                    editMessage.setEnabled(true);
                                    btnSend.setEnabled(true);
                                }
                            });
                        }
                    } else {
                        mainHandler.post(() -> {
                            if (!isFragmentSafe()) return;
                            Toast.makeText(context(), getString(R.string.error_starting_convo_code), Toast.LENGTH_SHORT)
                                    .show();
                        });
                    }
                }
            }
        });
    }


    private void updateEphemeralUI(MaterialButton btn, LinearLayout container) {
        if (container == null || btn == null) return;
        
        int errorColor = com.google.android.material.color.MaterialColors.getColor(container, com.google.android.material.R.attr.colorError);
        int errorContainer = com.google.android.material.color.MaterialColors.getColor(container, com.google.android.material.R.attr.colorErrorContainer);
        int normalTint = com.google.android.material.color.MaterialColors.getColor(container, com.google.android.material.R.attr.colorOnSurfaceVariant);
        int normalBg = com.google.android.material.color.MaterialColors.getColor(container, com.google.android.material.R.attr.colorSurfaceVariant);

        if (isEphemeral) {
            btn.setIconResource(R.drawable.ic_lock_24);
            btn.setIconTint(android.content.res.ColorStateList.valueOf(errorColor));
            container.setBackgroundColor(errorContainer);
        } else {
            btn.setIconResource(R.drawable.ic_lock_open_24);
            btn.setIconTint(android.content.res.ColorStateList.valueOf(normalTint));
            container.setBackgroundColor(normalBg);
        }
    }

    private void setupNavigationPill(View view) {
        // Navigation pill intentionally disabled in ConversationFragment.
        // It only belongs in ProfileFragment (search / favorites navigation).
    }
}

